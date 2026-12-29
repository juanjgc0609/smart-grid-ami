package ami.comun.metricas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class EscritorMetricasCsvTest {

    @TempDir
    Path carpeta;

    private static LinkedHashMap<String, LongSupplier> columnas(LongSupplier a, LongSupplier b) {
        LinkedHashMap<String, LongSupplier> m = new LinkedHashMap<>();
        m.put("enviados", a);
        m.put("recibidos", b);
        return m;
    }

    private static List<String> lineas(Path f) throws IOException {
        return Files.readAllLines(f, StandardCharsets.UTF_8);
    }

    @Test
    void escribeCabeceraYExactamenteUnaFilaFinal() throws Exception {
        Path f = carpeta.resolve("sub/m.csv");               // la carpeta se crea sola
        EscritorMetricasCsv e = new EscritorMetricasCsv(f, columnas(() -> 7, () -> 5));
        e.iniciar(3600);                                      // el periodico no llega a correr
        e.close();
        List<String> l = lineas(f);
        assertEquals(2, l.size(), l.toString());
        assertEquals("marcaTiempoMs,iso,enviados,recibidos", l.get(0));
        assertTrue(l.get(1).endsWith(",7,5"), l.get(1));
    }

    @Test
    void cierreConcurrenteEsSeguroYNoHayFilasDespuesDeLaFinal() throws Exception {
        Path f = carpeta.resolve("m.csv");
        AtomicInteger llamadas = new AtomicInteger();
        EscritorMetricasCsv e = new EscritorMetricasCsv(f, columnas(llamadas::incrementAndGet, () -> 0));
        e.iniciar(3600);
        int cierres = 8;
        CountDownLatch salida = new CountDownLatch(1);
        List<Integer> vistas = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> hilos = new ArrayList<>();
        for (int i = 0; i < cierres; i++) {
            Thread t = new Thread(() -> {
                try {
                    salida.await();
                    e.close();
                    vistas.add(lineas(f).size());             // al volver de close() la fila final ya esta escrita
                } catch (Exception ex) {
                    vistas.add(-1);
                }
            });
            hilos.add(t);
            t.start();
        }
        Thread filas = new Thread(() -> {
            try {
                salida.await();
            } catch (InterruptedException ex) {
                return;
            }
            for (int i = 0; i < 200; i++) {
                e.escribirFila();                             // filas periodicas compitiendo con el cierre
            }
        });
        filas.start();
        salida.countDown();
        for (Thread t : hilos) {
            t.join();
        }
        filas.join();
        int finales = lineas(f).size();
        for (int v : vistas) {
            assertEquals(finales, v, "un llamador de close() volvio antes de la fila final");
        }
        e.escribirFila();
        e.close();
        assertEquals(finales, lineas(f).size(), "no debe haber filas despues de la final");
        assertEquals(llamadas.get() + 1, finales);            // una fila por lectura de contadores, mas la cabecera
    }

    @Test
    void siIniciarFallaNoSeEscribeFilaFinalNiCsvSinCabecera() throws Exception {
        Path archivoNormal = carpeta.resolve("ocupado");
        Files.write(archivoNormal, new byte[] {1});
        Path f = archivoNormal.resolve("m.csv");              // el "directorio" padre es un archivo: no se puede crear
        EscritorMetricasCsv e = new EscritorMetricasCsv(f, columnas(() -> 1, () -> 2));
        assertThrows(IOException.class, () -> e.iniciar(1));
        e.close();
        assertFalse(Files.exists(f));
    }

    @Test
    void cerrarSinIniciarNoEscribeNada() throws Exception {
        Path f = carpeta.resolve("nunca.csv");
        EscritorMetricasCsv e = new EscritorMetricasCsv(f, columnas(() -> 1, () -> 2));
        e.close();
        assertFalse(Files.exists(f));
        assertThrows(IllegalStateException.class, () -> e.iniciar(1));
    }

    @Test
    void unContadorQueFallaSeEscribeComoMenosUnoYNoTumbaLaFila() throws Exception {
        Path f = carpeta.resolve("m.csv");
        EscritorMetricasCsv e = new EscritorMetricasCsv(f, columnas(() -> {
            throw new IllegalStateException("roto");
        }, () -> 4));
        e.iniciar(3600);
        e.close();
        assertTrue(lineas(f).get(1).endsWith(",-1,4"));
    }

    @Test
    void laTareaPeriodicaSigueVivaAunqueUnContadorFalle() throws Exception {
        Path f = carpeta.resolve("m.csv");
        CountDownLatch dosFilas = new CountDownLatch(2);
        EscritorMetricasCsv e = new EscritorMetricasCsv(f, columnas(() -> {
            dosFilas.countDown();
            throw new IllegalStateException("roto");
        }, () -> 0));
        e.iniciar(1);
        assertTrue(dosFilas.await(15, TimeUnit.SECONDS), "la tarea periodica se detuvo tras la primera excepcion");
        e.close();
        assertTrue(lineas(f).size() >= 4);                    // cabecera + 2 periodicas + final
    }

    @Test
    void archivoParaUsaServicioInstanciaYSello() {
        String nombre = EscritorMetricasCsv.archivoPara(carpeta, "cola", "Cola-127.0.0.1-10020").getFileName().toString();
        assertTrue(nombre.matches("cola-Cola-127\\.0\\.0\\.1-10020-\\d{8}-\\d{6}\\.csv"), nombre);
    }
}
