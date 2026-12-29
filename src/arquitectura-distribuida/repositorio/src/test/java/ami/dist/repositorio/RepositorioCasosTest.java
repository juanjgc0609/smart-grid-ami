package ami.dist.repositorio;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.ice.ArranqueServicio;
import ami.comun.persistencia.*;
import com.zeroc.Ice.Util;
import org.junit.jupiter.api.*;

@Timeout(15)
class RepositorioCasosTest {

    // Servidor del repositorio en un puerto libre de localhost mas un cliente ICE real.
    static final class Entorno implements AutoCloseable {
        final ArranqueServicio servidor;
        final com.zeroc.Ice.Communicator cliente = Util.initialize();
        final RepositorioDatosRedI contadores;
        final RepositorioDatosRedPrx remoto;

        Entorno(RepositorioMemoria memoria) {
            var propiedades = Util.createProperties();
            propiedades.setProperty("Repositorio.Endpoints", "tcp -h 127.0.0.1 -p 0");
            propiedades.setProperty("Ami.ResumenSeg", "0");

            servidor = new ArranqueServicio("repositorio", "Repositorio", propiedades);
            contadores = ServidorRepositorio.publicar(servidor, memoria);
            servidor.activar();

            var cadenaProxy = servidor.adaptador()
                .createProxy(Util.stringToIdentity("RepositorioDatosRed")).toString();
            remoto = RepositorioDatosRedPrx.uncheckedCast(cliente.stringToProxy(cadenaProxy));
        }

        public void close() {
            cliente.destroy();
            servidor.close();
        }
    }

    // Un evento critico sin idMensaje se rechaza con un error claro y el mensaje sigue pendiente
    // en la bandeja: si no se pudo guardar de forma idempotente, no se debe dar por procesado.
    @Test
    void validacionCriticaLlegaAlClienteSinMarcarProcesada() throws Exception {
        try (var entorno = new Entorno(new RepositorioMemoria())) {
            var lectura = new Lectura("M", "T", 1, 120, 1, 1, "LAST_GASP", 2);
            entorno.remoto.registrarEnBandeja("c",
                new SenalCritica[]{new SenalCritica("id", "M", 1, lectura)});
            var eventoSinId = new EventoRed("M", "T", 1, "LAST_GASP", "CORTE", 1, "", 2);

            var error = assertThrows(ErrorAmi.class, () ->
                entorno.remoto.guardarEventosCriticos("c", new EventoRed[]{eventoSinId}, new String[]{"id"}));

            assertEquals("Un evento critico sin idMensaje no se puede guardar de forma idempotente: M LAST_GASP",
                error.razon);
            assertEquals(1, entorno.remoto.pendientesBandeja(10).length);
            assertEquals(0, entorno.contadores.criticosInsertados());
            assertEquals(1, entorno.contadores.errores());
        }
    }

    // Un argumento invalido se informa al cliente como ErrorAmi, se cuenta como error y
    // no suma lecturas guardadas: las metricas del repositorio no deben inflarse con fallos.
    @Test
    void argumentoInvalidoConservaMensajeYNoCuentaLecturas() {
        var memoriaQueFalla = new RepositorioMemoria() {
            @Override
            public void guardarLecturas(String id, Lectura[] lote) {
                throw new IllegalArgumentException("corrida obligatoria");
            }
        };
        try (var entorno = new Entorno(memoriaQueFalla)) {
            var error = assertThrows(ErrorAmi.class, () -> entorno.remoto.guardarLecturas("", new Lectura[0]));

            assertEquals("corrida obligatoria", error.razon);
            assertEquals(1, entorno.contadores.llamadas());
            assertEquals(1, entorno.contadores.errores());
            assertEquals(0, entorno.contadores.lecturasGuardadas());
        }
    }

    // Un fallo inesperado (bug o base caida) solo muestra un mensaje generico al cliente:
    // los detalles internos no se filtran por la red, pero el error queda contado.
    @Test
    void falloInesperadoOcultaDetalleInternoAlCliente() {
        var memoriaQueFalla = new RepositorioMemoria() {
            @Override
            public Topologia obtenerTopologia() {
                throw new IllegalStateException("detalle privado");
            }
        };
        try (var entorno = new Entorno(memoriaQueFalla)) {
            var error = assertThrows(ErrorAmi.class, () -> entorno.remoto.obtenerTopologia());

            assertEquals("error interno del repositorio", error.razon);
            assertEquals(1, entorno.contadores.errores());
        }
    }

    // Un usuario desconocido produce AccesoDenegado, que es un resultado de negocio esperado:
    // cuenta como llamada pero no como error del servicio.
    @Test
    void usuarioDesconocidoConservaAccesoDenegadoSinContarloComoError() {
        try (var entorno = new Entorno(new RepositorioMemoria())) {
            var denegado = assertThrows(AccesoDenegado.class, () -> entorno.remoto.buscarUsuario("nadie"));

            assertEquals("usuario desconocido", denegado.razon);
            assertEquals(1, entorno.contadores.llamadas());
            assertEquals(0, entorno.contadores.errores());
        }
    }

    // La bandeja entrega pendientes en orden y con limite, marcar procesadas es idempotente
    // y un mensaje ya procesado no vuelve a quedar pendiente al reenviarse (Reliable Messaging).
    @Test
    void memoriaPaginaPendientesYMarcarProcesadasEsIdempotente() throws Exception {
        try (var entorno = new Entorno(new RepositorioMemoria())) {
            var lectura = new Lectura("M", "T", 1, 120, 1, 1, "LAST_GASP", 2);
            entorno.remoto.registrarEnBandeja("c", new SenalCritica[]{
                new SenalCritica("1", "M", 1, lectura),
                new SenalCritica("2", "M", 2, lectura)});

            assertEquals("1", entorno.remoto.pendientesBandeja(1)[0].idMensaje);
            assertEquals(0, entorno.remoto.pendientesBandeja(0).length);

            entorno.remoto.marcarProcesadas(new String[]{"1", "ausente"});
            entorno.remoto.marcarProcesadas(new String[]{"1"});

            var pendientes = entorno.remoto.pendientesBandeja(10);
            assertEquals(1, pendientes.length);
            assertEquals("2", pendientes[0].idMensaje);

            var reenviado = entorno.remoto.registrarEnBandeja("c",
                new SenalCritica[]{new SenalCritica("1", "M", 1, lectura)});
            assertEquals(0, reenviado.length);
        }
    }

    // Guardar un resultado de analitica con la misma corrida lo sustituye (no lo acumula) y
    // el mes 0 o negativo devuelve todos los meses: la consulta siempre ve la ultima version.
    @Test
    void memoriaSustituyeResultadoYConsultaTodosLosMeses() throws Exception {
        try (var entorno = new Entorno(new RepositorioMemoria())) {
            assertEquals(0, entorno.remoto.consultarBalance("ausente", 0).length);

            var enero = new BalanceTransformador();
            enero.mes = 1;
            var febrero = new BalanceTransformador();
            febrero.mes = 2;
            var resultado = new ResultadoAnalitica();
            resultado.idCorrida = "c";
            resultado.porTransformador = new BalanceTransformador[]{enero, febrero};
            entorno.remoto.guardarResultado(resultado, 10);

            assertEquals(2, entorno.remoto.consultarBalance("c", 0).length);
            assertEquals(2, entorno.remoto.consultarBalance("c", -1).length);

            resultado.porTransformador = new BalanceTransformador[]{febrero};
            entorno.remoto.guardarResultado(resultado, 20);

            assertEquals(1, entorno.remoto.consultarBalance("c", 0).length);
            assertEquals(0, entorno.remoto.consultarBalance("c", 1).length);
        }
    }

    // Un modo de repositorio desconocido falla al arrancar, antes de intentar abrir la base:
    // un error de configuracion se detecta de inmediato y con un mensaje claro.
    @Test
    void modoDesconocidoSeRechazaAntesDeAbrirBaseDeDatos() {
        var propiedades = Util.createProperties();
        propiedades.setProperty("Ami.Repositorio", "otro");

        var error = assertThrows(IllegalArgumentException.class, () -> ServidorRepositorio.crear(propiedades));

        assertEquals("Ami.Repositorio debe ser jdbc o memoria", error.getMessage());
    }
}
