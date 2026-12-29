package ami.comun.eventos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Circuito;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.Medidor;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.dominio.MapaTopologia;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReglasEstadoTest {

    private static final long VENTANA = 1000;
    private final CodigosEvento codigos = new CodigosEvento();
    private final CategorizadorEventos categorizador = new CategorizadorEventos(codigos);
    private ReglasEstado reglas;

    @BeforeEach
    void preparar() {
        Topologia t = new Topologia(
                new Circuito[] {new Circuito("MT-01", "Circuito 1", "SUB-1", "Zona A", 13.2)},
                new Transformador[] {
                    new Transformador("T-101", "MT-01", "MACRO-T-101", 75, 0, 0, "b"),
                    new Transformador("T-102", "MT-01", "MACRO-T-102", 75, 0, 0, "b")},
                new Medidor[] {new Medidor("SM-0001", "T-101", "Residencial", 0, 0, 2)});
        reglas = new ReglasEstado(new MapaTopologia(t), codigos, VENTANA);
    }

    private EventoRed evento(String transformador, String codigo, long ts) {
        return categorizador.categorizar(new Lectura("SM-0001", transformador, ts, 1, 1, 1, codigo, ts + 5)).get();
    }

    private Lectura normal(String transformador, long ts) {
        return new Lectura("SM-0001", transformador, ts, 1, 1, 1, "NORMAL", ts + 5);
    }

    @Test
    void cadaCategoriaDaSuEstado() {
        assertEquals(EstadoOperativo.SinServicio,
                reglas.aplicar(List.of(evento("T-101", "LAST_GASP", 10))).get(0).estado);
        assertEquals(EstadoOperativo.Critico,
                reglas.aplicar(List.of(evento("T-102", "FRAUD", 10))).get(0).estado);
    }

    @Test
    void devuelveZonaYCircuito() {
        EstadoTransformador e = reglas.aplicar(List.of(evento("T-101", "OVERLOAD", 10))).get(0);
        assertEquals(EstadoOperativo.Alerta, e.estado);
        assertEquals("MT-01", e.circuitId);
        assertEquals("Zona A", e.zona);
        assertEquals("OVERLOAD", e.ultimoEvento);
        assertEquals(10, e.tsMedicion);
        assertEquals(15, e.tsEmisionOrigen);
    }

    @Test
    void soloDevuelveLosQueCambian() {
        assertEquals(1, reglas.aplicar(List.of(evento("T-101", "VOLTAGE_SAG", 10))).size());
        // mismo estado otra vez: sin cambios
        assertTrue(reglas.aplicar(List.of(evento("T-101", "OVERLOAD", 20))).isEmpty());
        // sube de gravedad: cambia
        assertEquals(EstadoOperativo.SinServicio,
                reglas.aplicar(List.of(evento("T-101", "LAST_GASP", 30))).get(0).estado);
    }

    @Test
    void noBajaDeGravedadPorEventoMenosGraveNiPorNormalDentroDeLaVentana() {
        reglas.aplicar(List.of(evento("T-101", "LAST_GASP", 100)));
        assertTrue(reglas.aplicar(List.of(evento("T-101", "VOLTAGE_SAG", 200))).isEmpty());
        assertTrue(reglas.aplicar(List.of(), List.of(normal("T-101", 300))).isEmpty());
        assertEquals(EstadoOperativo.SinServicio, reglas.estadoActual("T-101"));
    }

    @Test
    void vuelveANormalPasadaLaVentana() {
        reglas.aplicar(List.of(evento("T-101", "LAST_GASP", 100)));
        List<EstadoTransformador> c = reglas.aplicar(List.of(), List.of(normal("T-101", 100 + VENTANA)));
        assertEquals(1, c.size());
        assertEquals(EstadoOperativo.Normal, c.get(0).estado);
        assertEquals("NORMAL", c.get(0).ultimoEvento);
        assertEquals(EstadoOperativo.Normal, reglas.estadoActual("T-101"));
    }

    @Test
    void eventoNuevoDespuesDeLaVentanaParteDeNormal() {
        reglas.aplicar(List.of(evento("T-101", "LAST_GASP", 100)));
        List<EstadoTransformador> c = reglas.aplicar(List.of(evento("T-101", "VOLTAGE_SAG", 5000)));
        assertEquals(EstadoOperativo.Alerta, c.get(0).estado);
    }

    @Test
    void codigoDesconocidoEsAlerta() {
        assertEquals(EstadoOperativo.Alerta, reglas.aplicar(List.of(evento("T-101", "RARO", 10))).get(0).estado);
    }

    @Test
    void loteConVariosTransformadoresYCambiosInternos() {
        // dentro de un mismo lote Alerta y luego SinServicio: un solo cambio con el estado final
        List<EstadoTransformador> c = reglas.aplicar(List.of(
                evento("T-101", "VOLTAGE_SAG", 10), evento("T-101", "LAST_GASP", 20), evento("T-102", "OVERLOAD", 30)));
        assertEquals(2, c.size());
        assertEquals(EstadoOperativo.SinServicio, c.get(0).estado);
        assertEquals(EstadoOperativo.Alerta, c.get(1).estado);
    }

    @Test
    void concurrenciaBasica() throws Exception {
        int hilos = 8;
        int porHilo = 500;
        // los transformadores propios de cada hilo (TH-n) deben existir en la topologia: los desconocidos se ignoran
        List<Transformador> trafos = new ArrayList<>();
        trafos.add(new Transformador("T-101", "MT-01", "MACRO-T-101", 75, 0, 0, "b"));
        for (int h = 0; h < hilos; h++) {
            trafos.add(new Transformador("TH-" + h, "MT-01", "MACRO-TH-" + h, 75, 0, 0, "b"));
        }
        reglas = new ReglasEstado(new MapaTopologia(new Topologia(
                new Circuito[] {new Circuito("MT-01", "Circuito 1", "SUB-1", "Zona A", 13.2)},
                trafos.toArray(new Transformador[0]), new Medidor[0])), codigos, VENTANA);
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int h = 0; h < hilos; h++) {
            final int hilo = h;
            futuros.add(pool.submit(() -> {
                int cambios = 0;
                for (int i = 0; i < porHilo; i++) {
                    // i < 1000 = ventana: nunca se normaliza. En cada llamada va un evento al
                    // transformador compartido T-101 y otro al transformador propio del hilo.
                    String codigo = (i % 3 == 0) ? "LAST_GASP" : "VOLTAGE_SAG";
                    cambios += reglas.aplicar(List.of(evento("T-101", codigo, i),
                            evento("TH-" + hilo, codigo, i))).size();
                }
                return cambios;
            }));
        }
        int totalCambios = 0;
        for (Future<Integer> f : futuros) {
            totalCambios += f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        // Cada transformador propio cambia 1 vez (empieza con LAST_GASP). El compartido cambia 1 vez
        // (directo a SinServicio) o 2 (primero Alerta por un VOLTAGE_SAG y luego SinServicio).
        assertTrue(totalCambios == hilos + 1 || totalCambios == hilos + 2, "cambios=" + totalCambios);
        assertEquals(EstadoOperativo.SinServicio, reglas.estadoActual("T-101"));
        for (int h = 0; h < hilos; h++) {
            assertEquals(EstadoOperativo.SinServicio, reglas.estadoActual("TH-" + h));
        }
    }

    @Test
    void ignoraTransformadoresQueNoEstanEnLaTopologiaYLosCuenta() {
        assertTrue(reglas.aplicar(List.of(evento("T-999", "LAST_GASP", 10))).isEmpty());
        assertTrue(reglas.aplicar(List.of(evento("T-888", "FRAUD", 11), evento("T-888", "OVERLOAD", 12))).isEmpty());
        assertEquals(3, reglas.eventosIgnorados());
        assertEquals(EstadoOperativo.Normal, reglas.estadoActual("T-999"));
        // los conocidos siguen funcionando
        assertEquals(EstadoOperativo.SinServicio,
                reglas.aplicar(List.of(evento("T-101", "LAST_GASP", 20))).get(0).estado);
        assertEquals(3, reglas.eventosIgnorados());
    }

    @Test
    void cargarCriticoSeNormalizaTrasLaVentana() {
        int n = reglas.cargar(new EstadoTransformador[] {
            new EstadoTransformador("T-101", "MT-01", "Zona A", EstadoOperativo.Critico, "FRAUD", 100, 105),
            new EstadoTransformador("T-102", "MT-01", "Zona A", EstadoOperativo.Normal, "NORMAL", 0, 0),
            new EstadoTransformador("T-999", "MT-01", "Zona A", EstadoOperativo.Critico, "FRAUD", 100, 105)});
        assertEquals(1, n);                                           // Normal y desconocido no se cargan
        assertEquals(EstadoOperativo.Critico, reglas.estadoActual("T-101"));
        assertTrue(reglas.aplicar(List.of(), List.of(normal("T-101", 100 + VENTANA - 1))).isEmpty());
        List<EstadoTransformador> c = reglas.aplicar(List.of(), List.of(normal("T-101", 100 + VENTANA)));
        assertEquals(1, c.size());
        assertEquals(EstadoOperativo.Normal, c.get(0).estado);
    }
}
