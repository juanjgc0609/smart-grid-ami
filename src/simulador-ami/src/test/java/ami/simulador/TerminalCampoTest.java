package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.Lectura;
import SmartGrid.SenalCritica;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.campo.*;
import ami.simulador.canal.*;
import ami.simulador.confiable.*;
import ami.simulador.fuente.FuenteDispositivo;
import ami.simulador.inyeccion.*;
import ami.simulador.metricas.RegistroEnvios;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TerminalCampoTest {
    private ControlCampo control(InyectorEventos inyector, AtomicBoolean detenido) {
        return new ControlCampo(Map.of("SM-1", inyector, "MACRO-T-1", inyector), Map.of("T-1", "MACRO-T-1"),
                new CodigosEvento(), detenido::get, () -> "corrida=prueba", () -> detenido.set(true));
    }

    private InyectorEventos inyector(RegistroInyecciones registro) {
        var inyector = new InyectorEventos(0, List.of("LAST_GASP"), 1, List.of(), registro);
        inyector.excluir(Set.of("MACRO-T-1"));
        return inyector;
    }

    @Test void erroresNoDetienenLectorNiCorridaYEofTampoco() {
        var detenido = new AtomicBoolean();
        var inyector = inyector(new RegistroInyecciones());
        var control = control(inyector, detenido);
        String comandos = "mal\ninyectar medidor NO LAST_GASP\ninyectar transformador NO LAST_GASP\n"
                + "inyectar medidor SM-1 NORMAL\ninyectar medidor SM-1 INVENTADO\n"
                + "inyectar medidor SM-1 OVERLOAD\ninyectar medidor SM-1 LAST_GASP\nestado\ncodigos\nayuda\n";
        var salida = new ByteArrayOutputStream();
        new TerminalCampo(new StringReader(comandos), new PrintStream(salida), detenido::get, control::ejecutar).run();
        String texto = salida.toString(StandardCharsets.UTF_8);
        assertTrue(texto.contains("Comando desconocido"));
        assertTrue(texto.contains("Medidor inexistente"));
        assertTrue(texto.contains("Transformador inexistente"));
        assertTrue(texto.contains("Codigo desconocido o NORMAL"));
        assertTrue(texto.contains("solicitudes_terminal_pendientes=2"));
        assertTrue(texto.contains("Codigos criticos (entrega confiable)"));
        assertTrue(texto.contains("alertas (lote normal): [OVERLOAD, VOLTAGE_SAG]"));
        assertTrue(texto.contains("Fin de entrada"));
        assertFalse(detenido.get());
        assertEquals(2, inyector.pendientesTerminal());   // OVERLOAD (alerta) y LAST_GASP se aceptan
    }

    @Test void salirPideApagadoYNoProcesaMasComandos() {
        var detenido = new AtomicBoolean();
        var inyector = inyector(new RegistroInyecciones());
        var control = control(inyector, detenido);
        new TerminalCampo(new StringReader("salir\ninyectar medidor SM-1 LAST_GASP\n"),
                new PrintStream(new ByteArrayOutputStream()), detenido::get, control::ejecutar).run();
        assertTrue(detenido.get());
        assertEquals(0, inyector.pendientesTerminal());
    }

    @Test void transformadorUsaMacroYNoPisaEventosReales() {
        var inyector = inyector(new RegistroInyecciones());
        control(inyector, new AtomicBoolean()).ejecutar(ComandoCampo.analizar("inyectar transformador T-1 LAST_GASP"));
        var real = lectura("MACRO-T-1", "VOLTAGE_SAG");
        assertSame(real, inyector.aplicar(real, 0));
        assertEquals(1, inyector.pendientesTerminal());
        var critica = inyector.aplicar(lectura("MACRO-T-1", "NORMAL"), 1);
        assertEquals("LAST_GASP", critica.codigoEvento);
        assertEquals("NORMAL", inyector.codigoOriginal(critica));
        assertEquals("INYECTADO_TERMINAL", inyector.origen(critica));
        assertEquals(0, inyector.pendientesTerminal());
        inyector.agotar("MACRO-T-1");
        assertThrows(IllegalArgumentException.class, () -> control(inyector, new AtomicBoolean())
                .ejecutar(ComandoCampo.analizar("inyectar transformador T-1 LAST_GASP")));
    }

    @Test void peticionesConcurrentesNoSePierden() throws Exception {
        var inyector = inyector(new RegistroInyecciones());
        var control = control(inyector, new AtomicBoolean());
        var pool = Executors.newFixedThreadPool(2);
        var empezar = new CountDownLatch(1);
        try {
            var solicitudes = pool.submit(() -> {
                empezar.await();
                for (int i = 0; i < 100; i++)
                    control.ejecutar(ComandoCampo.analizar("inyectar medidor SM-1 LAST_GASP"));
                return null;
            });
            var lecturas = pool.submit(() -> {
                empezar.await();
                int criticas = 0;
                for (int i = 0; i < 100; i++) {
                    var l = inyector.aplicar(lectura("SM-1", "NORMAL"), i);
                    if (inyector.origen(l).equals("INYECTADO_TERMINAL")) criticas++;
                }
                return criticas;
            });
            empezar.countDown();
            solicitudes.get(5, TimeUnit.SECONDS);
            int emitidas = lecturas.get(5, TimeUnit.SECONDS);
            while (inyector.pendientesTerminal() > 0) {
                assertEquals("INYECTADO_TERMINAL", inyector.origen(inyector.aplicar(lectura("SM-1", "NORMAL"), 101)));
                emitidas++;
            }
            assertEquals(100, emitidas);
        } finally { pool.shutdownNow(); }
    }

    @Test void terminalSalePorRutaMonolitoYQuedaEnCsv(@TempDir Path tmp) throws Exception {
        comprobarEnvio(tmp, false);
    }

    @Test void terminalSalePorEmisorConfiableYQuedaEnCsv(@TempDir Path tmp) throws Exception {
        comprobarEnvio(tmp, true);
    }

    private void comprobarEnvio(Path tmp, boolean distribuida) throws Exception {
        var inyecciones = new RegistroInyecciones();
        var inyector = inyector(inyecciones);
        var registro = new RegistroEnvios(); registro.iniciar();
        var recibidas = new CopyOnWriteArrayList<Lectura>();
        CanalEnvio canal = new CanalEnvio() {
            public ResultadoEnvio enviar(Lectura[] lote) { fail("Solo debe haber criticas"); return null; }
            public ResultadoEnvio enviarCriticos(Lectura[] lote) {
                assertFalse(distribuida);
                recibidas.addAll(Arrays.asList(lote));
                return ResultadoEnvio.exito(lote.length, lote.length, 1);
            }
            public ResultadoConfiable entregarConfiable(SenalCritica[] senales, int intento) {
                assertTrue(distribuida);
                for (var s : senales) recibidas.add(s.lectura);
                return ResultadoConfiable.confirmados(Arrays.stream(senales).map(s -> s.idMensaje).toArray(String[]::new));
            }
            public void cerrar() { }
        };
        var pool = Executors.newScheduledThreadPool(1);
        var fin = new CountDownLatch(1);
        EmisorConfiable confiable = distribuida
                ? new EmisorConfiable(canal, new BandejaSalida(tmp.resolve("outbox"), "terminal"), registro, "terminal", 1000, 10)
                : null;
        FuenteDispositivo fuente = new FuenteDispositivo() {
            boolean emitida;
            public String dispositivoId() { return "SM-1"; }
            public Lectura siguiente() {
                if (emitida) return null;
                emitida = true;
                return lectura("SM-1", "NORMAL");
            }
            public void close() { }
        };
        try {
            var control = control(inyector, new AtomicBoolean());
            new TerminalCampo(new StringReader("comando_mal\ninyectar medidor SM-1 LAST_GASP\n"),
                    new PrintStream(new ByteArrayOutputStream()), () -> false, control::ejecutar).run();
            var emisor = new EmisorTransformador("T-1", List.of(fuente), inyector, canal, registro,
                    new CodigosEvento(), 10, PerfilCarga.constante(10000), pool, System.nanoTime(), () -> false,
                    fin::countDown, confiable);
            emisor.arrancar();
            assertTrue(fin.await(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            if (confiable != null) confiable.cerrar(5000);
        }
        assertEquals(0, registro.emisoresDetenidosPorError());
        assertEquals(1, recibidas.size());
        assertEquals("LAST_GASP", recibidas.get(0).codigoEvento);
        assertTrue(recibidas.get(0).tsEmision > 0);
        registro.terminar();
        registro.escribir(tmp, "terminal", distribuida ? "distribuida" : "monolito", "sintetico");
        var filas = Files.readAllLines(tmp.resolve("criticas_terminal.csv"));
        assertEquals(2, filas.size());
        assertTrue(filas.get(1).contains("INYECTADO_TERMINAL"));
        if (distribuida) assertTrue(filas.get(1).contains("CONFIRMADO"));
        assertEquals(1, inyecciones.cantidad());
        assertTrue(Files.readString(inyecciones.escribir(tmp, "terminal")).contains("TERMINAL"));
    }

    private static Lectura lectura(String id, String codigo) {
        return new Lectura(id, "T-1", 1738368030000L, 120, 1, 1, codigo, 0);
    }
}
