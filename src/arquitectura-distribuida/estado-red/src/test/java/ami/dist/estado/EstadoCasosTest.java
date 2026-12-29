package ami.dist.estado;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.estado.*;
import ami.comun.eventos.*;
import ami.comun.dominio.MapaTopologia;
import java.util.*;
import org.junit.jupiter.api.*;

@Timeout(15)
class EstadoCasosTest {

    // Un transformador T en la zona Z1 con un observador suscrito; los avisos entregados
    // al observador se acumulan en la lista para poder comprobarlos.
    static final class Entorno implements AutoCloseable {
        final com.zeroc.Ice.Communicator comunicador = com.zeroc.Ice.Util.initialize();
        final List<EstadoTransformador> avisos = new ArrayList<>();
        final TableroEstado tablero =
            new TableroEstado((observador, cambios, fallo) -> avisos.addAll(Arrays.asList(cambios)));
        final ServicioEstadoRedI servicio = new ServicioEstadoRedI(tablero);
        final PublicadorEstadoI publicador = new PublicadorEstadoI(tablero);
        final ReglasEstado reglas;

        Entorno() throws Exception {
            var mapa = new MapaTopologia(new Topologia(
                new Circuito[]{new Circuito("C", "c", "S", "Z1", 1)},
                new Transformador[]{new Transformador("T", "C", "M", 1, 0, 0, "b")},
                new Medidor[0]));
            reglas = new ReglasEstado(mapa, new CodigosEvento(), 100);
            tablero.inicializar(TableroEstado.estadosIniciales(mapa));

            var observador = ObservadorEstadoPrx.uncheckedCast(comunicador.stringToProxy("obs:tcp -p 1"));
            servicio.suscribir(new Credencial("", new String[]{"Z1"}), observador, null);
        }

        // Aplica un evento de red a las reglas y publica los cambios de estado resultantes.
        void evento(String codigo, long ts) {
            publicar(reglas.aplicar(List.of(new EventoRed("M", "T", ts, codigo, "", 1, "", ts))));
        }

        void publicar(List<EstadoTransformador> cambios) {
            publicador.publicarCambios(cambios.toArray(EstadoTransformador[]::new), null);
        }

        EstadoOperativo actual() throws Exception {
            var credencial = new Credencial("", new String[]{"Z1"});
            return servicio.consultarEstado(credencial, null)[0].estado;
        }

        public void close() {
            comunicador.destroy();
        }
    }

    // El estado solo escala con la gravedad del evento (Normal, Alerta, Critico, SinServicio)
    // y cada escalon se notifica una vez: el operador ve el peor estado vigente.
    @Test
    void gravedadSubeDesdeNormalHastaSinServicio() throws Exception {
        try (var entorno = new Entorno()) {
            assertEquals(EstadoOperativo.Normal, entorno.actual());

            entorno.evento("VOLTAGE_SAG", 1);
            assertEquals(EstadoOperativo.Alerta, entorno.actual());

            entorno.evento("TAMPER_ALARM", 2);
            assertEquals(EstadoOperativo.Critico, entorno.actual());

            entorno.evento("LAST_GASP", 3);
            assertEquals(EstadoOperativo.SinServicio, entorno.actual());

            assertEquals(3, entorno.avisos.size());
            assertEquals(3, entorno.publicador.cambiosRecibidos());
        }
    }

    // Un evento del mismo nivel, uno menor o una lectura normal no degradan el estado ni
    // generan avisos: evita ruido al operador y que un evento leve tape uno grave.
    @Test
    void mismoNivelYMenoresNoGeneranNotificacion() throws Exception {
        try (var entorno = new Entorno()) {
            entorno.evento("TAMPER_ALARM", 1);
            entorno.avisos.clear();

            entorno.evento("TAMPER_ALARM", 2);
            entorno.evento("VOLTAGE_SAG", 3);
            var lecturaNormal = new Lectura("M", "T", 4, 120, 1, 1, "NORMAL", 4);
            entorno.publicar(entorno.reglas.aplicar(List.of(), List.of(lecturaNormal)));

            assertTrue(entorno.avisos.isEmpty());
            assertEquals(EstadoOperativo.Critico, entorno.actual());
            assertEquals(1, entorno.publicador.cambiosRecibidos());
        }
    }

    // Tras un corte, una lectura normal solo devuelve el transformador a Normal cuando se
    // cumple la ventana (100): una lectura aislada y temprana no puede ocultar una falla reciente.
    @Test
    void lecturaNormalSoloNormalizaAlVencerLaVentana() throws Exception {
        try (var entorno = new Entorno()) {
            entorno.evento("LAST_GASP", 10);

            var lecturaAntesDeLaVentana = new Lectura("M", "T", 109, 120, 1, 1, "NORMAL", 109);
            entorno.publicar(entorno.reglas.aplicar(List.of(), List.of(lecturaAntesDeLaVentana)));
            assertEquals(EstadoOperativo.SinServicio, entorno.actual());

            var lecturaEnElLimite = new Lectura("M", "T", 110, 120, 1, 1, "NORMAL", 110);
            entorno.publicar(entorno.reglas.aplicar(List.of(), List.of(lecturaEnElLimite)));
            assertEquals(EstadoOperativo.Normal, entorno.actual());

            assertEquals(2, entorno.avisos.size());
            assertEquals(110, entorno.avisos.get(1).tsMedicion);
        }
    }

    // Un observador nuevo recibe como foto inicial el ultimo estado publicado, y las consultas
    // solo devuelven las zonas autorizadas: un operador no ve zonas ajenas ni sin zonas.
    @Test
    void fotoInicialReflejaUltimaPublicacionYFiltraZonaDesconocida() throws Exception {
        try (var entorno = new Entorno()) {
            entorno.evento("LAST_GASP", 5);
            var observadorNuevo = ObservadorEstadoPrx.uncheckedCast(
                entorno.comunicador.stringToProxy("otro:tcp -p 1"));

            var foto = entorno.servicio.suscribir(new Credencial("", new String[]{"Z1"}), observadorNuevo, null);

            assertEquals(EstadoOperativo.SinServicio, foto[0].estado);
            assertEquals(5, foto[0].tsMedicion);
            assertEquals(0, entorno.servicio.consultarEstado(new Credencial("", new String[]{"Z2"}), null).length);
            assertEquals(0, entorno.servicio.consultarEstado(new Credencial("", new String[0]), null).length);
        }
    }

    // Si la entrega a un observador falla, se le retira de la lista (no se reintenta eternamente)
    // pero el estado consultable sigue actualizandose: un cliente caido no bloquea a los demas.
    @Test
    void falloDeEntregaRetiraObservadorSinAfectarLaFoto() throws Exception {
        try (var comunicador = com.zeroc.Ice.Util.initialize()) {
            var intentos = new java.util.concurrent.atomic.AtomicInteger();
            var tablero = new TableroEstado((observador, cambios, fallo) -> {
                intentos.incrementAndGet();
                fallo.run();
            });
            var servicio = new ServicioEstadoRedI(tablero);
            var publicador = new PublicadorEstadoI(tablero);
            var credencial = new Credencial("", new String[]{"Z1"});
            var observadorCaido = ObservadorEstadoPrx.uncheckedCast(comunicador.stringToProxy("falla:tcp -p 1"));
            servicio.suscribir(credencial, observadorCaido, null);

            publicador.publicarCambios(new EstadoTransformador[]{EstadoRedTest.estado("T1", "Z1", 1)}, null);
            assertEquals(0, tablero.cantidadObservadores());

            publicador.publicarCambios(new EstadoTransformador[]{EstadoRedTest.estado("T1", "Z1", 2)}, null);

            assertEquals(1, intentos.get());
            assertEquals(2, servicio.consultarEstado(credencial, null)[0].tsMedicion);
        }
    }

    // Una credencial ausente o un observador nulo se rechazan con AccesoDenegado y no se
    // registra ningun observador de mas: el servicio valida sus entradas antes de actuar.
    @Test
    void credencialAusenteYObservadorNuloSeRechazan() throws Exception {
        try (var entorno = new Entorno()) {
            var sinCredencial = assertThrows(AccesoDenegado.class,
                () -> entorno.servicio.consultarEstado(null, null));
            var sinObservador = assertThrows(AccesoDenegado.class,
                () -> entorno.servicio.suscribir(new Credencial("", new String[]{"Z1"}), null, null));

            assertEquals("credencial ausente", sinCredencial.razon);
            assertEquals("observador ausente", sinObservador.razon);
            assertEquals(1, entorno.tablero.cantidadObservadores());
        }
    }
}
