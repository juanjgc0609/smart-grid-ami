package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import SmartGrid.SenalCritica;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.canal.ResultadoConfiable;
import ami.simulador.canal.ResultadoEnvio;
import ami.simulador.confiable.BandejaSalida;
import ami.simulador.confiable.EmisorConfiable;
import ami.simulador.metricas.RegistroEnvios;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** EmisorConfiable (Reliable Messaging Source) con un canal falso que decide que confirmar. */
class EmisorConfiableTest {
    private static final String CORRIDA = "rm";

    /** Canal falso: anota cada llamada (id, intento, tsEmision) y confirma segun la funcion recibida. */
    private static final class CanalFalso implements CanalEnvio {
        final List<String> ids = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> intentos = Collections.synchronizedList(new ArrayList<>());
        final List<Long> marcas = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger llamadas = new AtomicInteger();
        final CountDownLatch primeraLlamada = new CountDownLatch(1);
        final BiFunction<SenalCritica[], Integer, ResultadoConfiable> decide;

        CanalFalso(BiFunction<SenalCritica[], Integer, ResultadoConfiable> decide) { this.decide = decide; }

        @Override public ResultadoEnvio enviar(Lectura[] lote) { throw new AssertionError("no debe usarse"); }

        @Override
        public ResultadoConfiable entregarConfiable(SenalCritica[] senales, int intento) {
            llamadas.incrementAndGet();
            for (SenalCritica s : senales) {
                ids.add(s.idMensaje);
                intentos.add(intento);
                marcas.add(s.lectura.tsEmision);
            }
            primeraLlamada.countDown();
            return decide.apply(senales, intento);
        }

        @Override public void cerrar() { }
    }

    private static ResultadoConfiable confirmarTodas(SenalCritica[] s) {
        return ResultadoConfiable.confirmados(java.util.Arrays.stream(s).map(x -> x.idMensaje).toArray(String[]::new));
    }

    private static Lectura critica(String medidor, long ts) {
        return new Lectura(medidor, "T-1", ts, 120, 1, 1, "LAST_GASP", 0);
    }

    private static EmisorConfiable emisor(CanalEnvio canal, Path outbox, RegistroEnvios registro) throws Exception {
        return new EmisorConfiable(canal, new BandejaSalida(outbox, CORRIDA), registro, CORRIDA, 20, 10);
    }

    private static List<String> filas(RegistroEnvios registro, Path carpeta) throws Exception {
        registro.terminar();
        registro.escribir(carpeta, CORRIDA, "distribuida", "sintetico");
        return Files.readAllLines(carpeta.resolve("criticas_" + CORRIDA + ".csv"));
    }

    private static boolean hayMsg(Path outbox) throws Exception {
        try (var archivos = Files.list(outbox.resolve(CORRIDA))) {
            return archivos.anyMatch(p -> p.getFileName().toString().endsWith(".msg"));
        }
    }

    @Test
    void confirmaAlPrimerIntento(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> confirmarTodas(s));
        EmisorConfiable e = emisor(canal, tmp, registro);
        assertTrue(e.aceptar(critica("SM-1", 1), "NORMAL", "INYECTADO_ALEATORIO", 0));
        assertTrue(canal.primeraLlamada.await(5, TimeUnit.SECONDS));
        e.cerrar(5000);

        assertEquals(List.of("rm-SM-1-1"), canal.ids);
        assertEquals(1, canal.llamadas.get());
        assertEquals(0, e.pendientes());
        assertFalse(hayMsg(tmp), "confirmada: el archivo se borra");
        List<String> f = filas(registro, tmp);
        assertEquals(2, f.size());
        String[] c = f.get(1).split(",", -1);
        assertEquals("1", c[0]);                                 // seq
        assertEquals("CONFIRMADO", c[8]);
        assertEquals("1", c[10]);                                // intentos
        assertFalse(c[9].isEmpty(), "latencia_ms presente");
        assertEquals(1, registro.criticasConfirmadas());
        assertEquals(0, registro.criticasReintentos());
    }

    @Test
    void sinAcuseReintentaHastaConfirmarYCuentaLosIntentos(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> i < 3 ? ResultadoConfiable.fallido() : confirmarTodas(s));
        EmisorConfiable e = emisor(canal, tmp, registro);
        e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0);
        e.cerrar(10_000);

        assertEquals(List.of(1, 2, 3), canal.intentos);
        List<String> f = filas(registro, tmp);
        assertEquals(2, f.size());
        String[] c = f.get(1).split(",", -1);
        assertEquals("CONFIRMADO", c[8]);
        assertEquals("3", c[10]);
        assertEquals(2, registro.criticasReintentos());
    }

    @Test
    void acuseDePerdidoLlevaAReintentoYUnaSolaFilaConfirmado(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        // la senal SI llega al receptor, pero en el primer intento no vuelve el acuse
        CanalFalso canal = new CanalFalso((s, i) -> i == 1 ? ResultadoConfiable.confirmados(new String[0]) : confirmarTodas(s));
        EmisorConfiable e = emisor(canal, tmp, registro);
        e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0);
        e.cerrar(10_000);

        assertEquals(List.of("rm-SM-1-1", "rm-SM-1-1"), canal.ids, "el receptor la ve dos veces (el receptor deduplica)");
        List<String> f = filas(registro, tmp);
        assertEquals(2, f.size(), "una sola fila por critica");
        assertTrue(f.get(1).contains(",CONFIRMADO,"));
        assertTrue(f.get(1).endsWith(",2"));
    }

    @Test
    void tsEmisionNoCambiaEntreIntentos(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> i < 3 ? ResultadoConfiable.fallido() : confirmarTodas(s));
        EmisorConfiable e = emisor(canal, tmp, registro);
        e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0);
        e.cerrar(10_000);

        assertEquals(3, canal.marcas.size());
        assertTrue(canal.marcas.get(0) > 0, "el emisor fija la marca");
        assertEquals(canal.marcas.get(0), canal.marcas.get(1));
        assertEquals(canal.marcas.get(0), canal.marcas.get(2));
        String[] c = filas(registro, tmp).get(1).split(",", -1);
        assertEquals(String.valueOf(canal.marcas.get(0)), c[4], "el CSV lleva la primera marca");
    }

    @Test
    void losIdsCumplenLaValidacionDelReceptorYElSeqEsPorMedidor(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        List<SenalCritica> vistas = Collections.synchronizedList(new ArrayList<>());
        CanalFalso canal = new CanalFalso((s, i) -> { vistas.addAll(List.of(s)); return confirmarTodas(s); });
        EmisorConfiable e = emisor(canal, tmp, registro);
        e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0);
        e.aceptar(critica("SM-1", 2), "NORMAL", "REAL", 0);
        e.aceptar(critica("SM-2", 1), "NORMAL", "REAL", 0);
        e.cerrar(5000);

        assertEquals(3, vistas.size());
        for (SenalCritica s : vistas) {
            assertTrue(s.seq > 0);
            assertEquals(CORRIDA + "-" + s.origenId + "-" + s.seq, s.idMensaje);
            assertEquals(s.origenId, s.lectura.meterId);
        }
        assertTrue(canal.ids.containsAll(List.of("rm-SM-1-1", "rm-SM-1-2", "rm-SM-2-1")));
    }

    @Test
    void alCerrarSinAcuseQuedaSinConfirmarYElArchivoSigueEnDisco(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> ResultadoConfiable.fallido());
        EmisorConfiable e = emisor(canal, tmp, registro);
        e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0);
        assertTrue(canal.primeraLlamada.await(5, TimeUnit.SECONDS));
        e.cerrar(100);
        e.cerrar(100);                                           // idempotente: no duplica filas

        assertTrue(hayMsg(tmp), "sin confirmar: el archivo NO se borra");
        List<String> f = filas(registro, tmp);
        assertEquals(2, f.size());
        String[] c = f.get(1).split(",", -1);
        assertEquals("SIN_CONFIRMAR", c[8]);
        assertTrue(Integer.parseInt(c[10]) >= 1);
        assertEquals("", c[9], "sin acuse no hay latencia");
        assertEquals(1, registro.criticasSinConfirmar());
        assertFalse(e.aceptar(critica("SM-1", 2), "NORMAL", "REAL", 0), "cerrado: ya no acepta");
    }

    @Test
    void reinicioConElMismoIdCorridaReenviaLoQueQuedoYElSeqContinua(@TempDir Path tmp) throws Exception {
        // primera ejecucion: nunca llega el acuse
        RegistroEnvios r1 = new RegistroEnvios(); r1.iniciar();
        CanalFalso sinAcuse = new CanalFalso((s, i) -> ResultadoConfiable.fallido());
        EmisorConfiable e1 = emisor(sinAcuse, tmp, r1);
        e1.aceptar(critica("SM-1", 1), "NORMAL", "INYECTADO_ALEATORIO", 0);
        e1.aceptar(critica("SM-2", 2), "NORMAL", "REAL", 0);
        assertTrue(sinAcuse.primeraLlamada.await(5, TimeUnit.SECONDS));
        e1.cerrar(100);
        long marca = sinAcuse.marcas.get(0);

        // segunda ejecucion: mismo idCorrida y mismo outbox
        RegistroEnvios r2 = new RegistroEnvios(); r2.iniciar();
        CanalFalso conAcuse = new CanalFalso((s, i) -> confirmarTodas(s));
        EmisorConfiable e2 = emisor(conAcuse, tmp, r2);
        assertTrue(conAcuse.primeraLlamada.await(5, TimeUnit.SECONDS), "reenvia sin que nadie acepte nada");
        e2.aceptar(critica("SM-1", 3), "NORMAL", "REAL", 0);
        e2.cerrar(5000);

        assertTrue(conAcuse.ids.containsAll(List.of("rm-SM-1-1", "rm-SM-2-1")));
        assertTrue(conAcuse.ids.contains("rm-SM-1-2"), "el seq continua (no reutiliza el 1)");
        assertEquals(marca, conAcuse.marcas.get(conAcuse.ids.indexOf("rm-SM-1-1")), "la marca original se conserva");
        assertFalse(hayMsg(tmp));
        assertEquals(3, r2.criticasConfirmadas());
        // las recargadas conservan el codigo original y dejan claro en el origen que son recargadas
        List<String> f = filas(r2, tmp);
        String recargada = f.stream().filter(x -> x.startsWith("1,SM-1,")).findFirst().orElseThrow();
        assertTrue(recargada.contains(",NORMAL,RECARGADA_OUTBOX:INYECTADO_ALEATORIO,CONFIRMADO,"), recargada);
    }

    @Test
    void unaLecturaInvalidaNoSeEnviaYQuedaComoInvalida(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> confirmarTodas(s));
        EmisorConfiable e = emisor(canal, tmp, registro);
        assertFalse(e.aceptar(critica("SM|1", 1), "NORMAL", "REAL", 0), "el id lleva '|': no serializable");
        e.cerrar(200);

        assertEquals(0, canal.llamadas.get(), "no se manda por la ruta confiable");
        assertFalse(hayMsg(tmp));
        List<String> f = filas(registro, tmp);
        assertEquals(2, f.size());
        assertTrue(f.get(1).contains(",INVALIDA,"));
        assertEquals(1, registro.criticasInvalidas());
        assertEquals(0, registro.criticasConfirmadas());
    }

    @Test
    void aceptarDespuesDeCerrarSeCuentaComoDescartada(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        EmisorConfiable e = emisor(new CanalFalso((s, i) -> confirmarTodas(s)), tmp, registro);
        e.cerrar(50);
        assertFalse(e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0));
        assertEquals(1, registro.criticasDescartadas());
    }

    @Test
    void variosHilosAceptanSinPerderNiRepetirIds(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> confirmarTodas(s));
        EmisorConfiable e = emisor(canal, tmp, registro);
        int hilos = 6, porHilo = 20;
        Thread[] ts = new Thread[hilos];
        for (int h = 0; h < hilos; h++) {
            final String medidor = "SM-" + (h % 2);            // dos medidores compartidos por varios hilos
            ts[h] = new Thread(() -> { for (int k = 0; k < porHilo; k++) e.aceptar(critica(medidor, k), "NORMAL", "REAL", 0); });
            ts[h].start();
        }
        for (Thread t : ts) t.join();
        e.cerrar(10_000);
        assertEquals(hilos * porHilo, registro.criticasConfirmadas());
        assertEquals(hilos * porHilo, new java.util.HashSet<>(canal.ids).size(), "ids distintos");
        assertFalse(hayMsg(tmp));
    }

    @Test
    void unaExcepcionDelCanalNoMataElHilo(@TempDir Path tmp) throws Exception {
        RegistroEnvios registro = new RegistroEnvios(); registro.iniciar();
        CanalFalso canal = new CanalFalso((s, i) -> {
            if (i == 1) throw new IllegalStateException("prueba");
            return confirmarTodas(s);
        });
        EmisorConfiable e = emisor(canal, tmp, registro);
        e.aceptar(critica("SM-1", 1), "NORMAL", "REAL", 0);
        e.cerrar(10_000);

        assertEquals(0, e.pendientes());
        List<String> f = filas(registro, tmp);
        assertEquals(2, f.size());
        assertTrue(f.get(1).contains(",CONFIRMADO,"));
        assertTrue(f.get(1).endsWith(",2"));
    }
}
