package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.campo.ComandoCampo;
import ami.simulador.campo.ControlCampo;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.canal.ResultadoEnvio;
import ami.simulador.fuente.FuenteDispositivo;
import ami.simulador.inyeccion.InyectorEventos;
import ami.simulador.inyeccion.RegistroInyecciones;
import ami.simulador.metricas.RegistroEnvios;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Terminal Portatil de Campo (TP-<transformador>) y alertas no criticas, a nivel de EmisorTransformador. */
class TerminalPortatilTest {
    private static final String TP = "TP-T-1";

    /** Un emisor con un medidor SM-1 y un macro (voltaje 100 + n, ts = 30000 n) de "ticks" lecturas cada uno. */
    private static final class Montaje {
        final RegistroInyecciones inyecciones = new RegistroInyecciones();
        final RegistroEnvios registro = new RegistroEnvios();
        final List<Lectura> normales = new CopyOnWriteArrayList<>();
        final List<Lectura> criticas = new CopyOnWriteArrayList<>();
        final CountDownLatch fin = new CountDownLatch(1);
        final InyectorEventos inyector;
        final EmisorTransformador emisor;
        final ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);

        Montaje(double prob, List<InyectorEventos.Programado> programados, int ticks, int cadencia, boolean conTp) {
            registro.iniciar();
            inyector = new InyectorEventos(prob, List.of("LAST_GASP"), 7, programados, inyecciones);
            inyector.excluir(conTp ? Set.of("MACRO-T-1", TP) : Set.of("MACRO-T-1"));
            CanalEnvio canal = new CanalEnvio() {
                public ResultadoEnvio enviar(Lectura[] l) { normales.addAll(List.of(l)); return ResultadoEnvio.exito(l.length, l.length, 1); }
                public ResultadoEnvio enviarCriticos(Lectura[] l) { criticas.addAll(List.of(l)); return ResultadoEnvio.exito(l.length, l.length, 1); }
                public void cerrar() { }
            };
            emisor = new EmisorTransformador("T-1", List.of(fuente("SM-1", ticks), fuente("MACRO-T-1", ticks)), inyector,
                    canal, registro, new CodigosEvento(), 100, PerfilCarga.constante(10000), pool, System.nanoTime(),
                    () -> false, fin::countDown);
            if (conTp) emisor.terminalCampo(TP, cadencia);
        }

        void correr() throws Exception {
            try {
                emisor.arrancar();
                assertTrue(fin.await(5, TimeUnit.SECONDS));
            } finally { pool.shutdownNow(); }
        }

        List<Lectura> deTp() {
            return java.util.stream.Stream.concat(normales.stream(), criticas.stream())
                    .filter(l -> l.meterId.equals(TP)).toList();
        }
    }

    private static FuenteDispositivo fuente(String id, int total) {
        return new FuenteDispositivo() {
            int n;
            public String dispositivoId() { return id; }
            public Lectura siguiente() {
                if (n >= total) return null;
                n++;
                return new Lectura(id, "T-1", 30000L * n, 100 + n, 5, 7, "NORMAL", 0);
            }
            public void close() { }
        };
    }

    @Test void alertaNoCriticaSaleEnElLoteNormalYNoDejaMetadatos() throws Exception {
        var m = new Montaje(0, List.of(new InyectorEventos.Programado(0, "SM-1", "OVERLOAD")), 3, 1, false);
        m.correr();
        assertEquals(0, m.criticas.size());
        var alerta = m.normales.stream().filter(l -> l.codigoEvento.equals("OVERLOAD")).toList();
        assertEquals(1, alerta.size());
        assertTrue(alerta.get(0).tsEmision > 0);
        assertEquals(1, m.inyecciones.cantidad());
        assertEquals("REAL", m.inyector.origen(alerta.get(0)), "olvidar() ya quito los metadatos");
    }

    @Test void terminalEmiteSegunCadenciaConElTiempoYVoltajeDelMacro() throws Exception {
        var m = new Montaje(0, List.of(), 4, 2, true);
        m.correr();
        var tp = m.deTp();
        assertEquals(2, tp.size(), "4 ticks con cadencia 2: ticks 0 y 2");
        assertEquals(2, m.registro.lecturasTerminal());
        // los ticks 0 y 2 corresponden a las lecturas n=1 y n=3 del macro
        assertEquals(30000L, tp.get(0).tsMedicion); assertEquals(101.0, tp.get(0).voltajeRms);
        assertEquals(90000L, tp.get(1).tsMedicion); assertEquals(103.0, tp.get(1).voltajeRms);
        for (Lectura l : tp) {
            assertEquals("T-1", l.transformerId);
            assertEquals(0.0, l.potenciaActivaKw); assertEquals(0.0, l.energiaAcumuladaKwh);
            assertEquals("NORMAL", l.codigoEvento); assertTrue(l.tsEmision > 0);
        }
        assertEquals(4 * 2 + 2, m.normales.size(), "8 del medidor y el macro, mas 2 del TP");
    }

    @Test void terminalNoRecibeInyeccionAleatoria() throws Exception {
        var m = new Montaje(1.0, List.of(), 6, 1, true);
        m.correr();
        assertEquals(6, m.deTp().size());
        assertTrue(m.deTp().stream().allMatch(l -> l.codigoEvento.equals("NORMAL")));
        assertEquals(6, m.inyecciones.cantidad(), "solo se inyecta el medidor SM-1 (6 lecturas); ni el macro ni el TP");
    }

    @Test void consolaInyectaAlTerminalYSeRechazaAlAgotarse() throws Exception {
        var m = new Montaje(0, List.of(), 3, 1, true);
        var control = new ControlCampo(Map.of("SM-1", m.inyector, "MACRO-T-1", m.inyector, TP, m.inyector),
                Map.of("T-1", "MACRO-T-1"), Set.of(TP), new CodigosEvento(), () -> false, () -> "x", () -> { });
        control.ejecutar(ComandoCampo.analizar("inyectar terminal TP-T-1 VOLTAGE_SAG"));
        m.correr();
        var tp = m.deTp();
        assertEquals("VOLTAGE_SAG", tp.get(0).codigoEvento);
        assertEquals("NORMAL", tp.get(1).codigoEvento);
        assertEquals(0, m.criticas.size(), "VOLTAGE_SAG no es critico");
        assertThrows(IllegalArgumentException.class,
                () -> control.ejecutar(ComandoCampo.analizar("inyectar terminal TP-T-1 LAST_GASP")),
                "el TP se agoto al terminar el emisor");
    }

    @Test void consolaTerminalValidaCodigosYDestinos() {
        var inyector = new InyectorEventos(0, List.of("LAST_GASP"), 1, List.of(), new RegistroInyecciones());
        var control = new ControlCampo(Map.of("SM-1", inyector, TP, inyector), Map.of(), Set.of(TP),
                new CodigosEvento(), () -> false, () -> "x", () -> { });
        assertTrue(control.ejecutar(ComandoCampo.analizar("inyectar terminal TP-T-1 OVERLOAD")).contains("TP-T-1"));
        for (String linea : new String[]{"inyectar terminal TP-T-1 NORMAL", "inyectar terminal TP-T-1 FOO",
                "inyectar terminal SM-1 LAST_GASP", "inyectar terminal TP-NO LAST_GASP", "inyectar medidor TP-T-1 LAST_GASP"})
            assertThrows(IllegalArgumentException.class, () -> control.ejecutar(ComandoCampo.analizar(linea)), linea);
        var codigos = control.ejecutar(ComandoCampo.analizar("codigos"));
        assertTrue(codigos.contains("Codigos criticos") && codigos.contains("alertas")
                && codigos.contains("LAST_GASP") && codigos.contains("VOLTAGE_SAG"));
        assertTrue(ComandoCampo.AYUDA.contains("inyectar terminal"));
    }
}
