package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.ErrorAmi;
import SmartGrid.Lectura;
import ami.comun.eventos.ExtractorCampos;
import ami.comun.persistencia.RepositorioMemoria;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Resumen periodico en CSV y apagado por la linea "salir" (EOF no apaga). */
class ResumenYApagadoTest {

    @Test
    void escritorPeriodicoProduceCabeceraYFilasConLosContadores(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp, 2000, "guardarLecturas")) {
            verificarCsv(tmp, m);
        }
    }

    /** Un lote de 2 lecturas que falla A PROPOSITO en guardarLecturas deja contadores conocidos; se comparan con el CSV. */
    private void verificarCsv(Path tmp, MonolitoDePrueba m) throws Exception {
        IngestaMonolito ingesta = m.servidor.ingesta();
        String trafo = m.mapa.transformadores().get(0);
        String medidor = m.mapa.medidoresDe(trafo).get(0);
        long ts = 1_700_000_000_000L;
        Lectura[] lote = {
            new Lectura(medidor, trafo, ts, 120.0, 1.5, 1000.0, "NORMAL", ts),
            new Lectura(medidor, trafo, ts + 30_000, 120.0, 1.5, 1000.0, "NORMAL", ts)};
        ErrorAmi error = assertThrows(ErrorAmi.class, () -> ingesta.recibirLote("c1", lote, null));
        assertTrue(error.razon.contains("guardarLecturas"), "fallo por otra causa: " + error.razon);
        Path csv = tmp.resolve("sub").resolve("resumen.csv");
        EscritorResumenCsv escritor = new EscritorResumenCsv(ingesta, csv);
        escritor.iniciar(1);
        // espera acotada (max ~5 s) a que aparezca al menos una fila periodica (cabecera + 1)
        long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Files.readAllLines(csv).size() < 2 && System.nanoTime() < limite) {
            Thread.sleep(50);
        }
        assertTrue(Files.readAllLines(csv).size() >= 2, "no aparecio ninguna fila periodica en 5 s");
        escritor.close();                         // fila final
        escritor.close();                         // idempotente

        List<String> lineas = Files.readAllLines(csv);
        assertEquals(EscritorResumenCsv.CABECERA, lineas.get(0));
        assertTrue(lineas.size() >= 3, "cabecera + 1 periodica + final, hubo " + lineas.size());
        String[] cabecera = lineas.get(0).split(",");
        assertEquals(10, cabecera.length);
        for (String fila : lineas.subList(1, lineas.size())) {
            String[] c = fila.split(",");
            assertEquals(10, c.length);
            assertEquals(ingesta.lotes(), Long.parseLong(c[2]));
            assertEquals(ingesta.lecturasRecibidas(), Long.parseLong(c[3]));
            assertEquals(ingesta.lecturasAceptadas(), Long.parseLong(c[4]));
            assertEquals(ingesta.lotesFallidos(), Long.parseLong(c[8]));
            assertEquals(ingesta.lecturasEnLotesFallidos(), Long.parseLong(c[9]));
        }
        // los contadores que supone el comentario del inicio
        assertEquals(1, ingesta.lotes());
        assertEquals(2, ingesta.lecturasRecibidas());
        assertEquals(1, ingesta.lotesFallidos());
        assertEquals(2, ingesta.lecturasEnLotesFallidos());
        assertEquals(0, ingesta.lecturasAceptadas());
    }

    @Test
    void cierreConcurrenteEscribeUnaSolaFilaFinalYAmbosEsperan(@TempDir Path tmp) throws Exception {
        IngestaMonolito ingesta = new IngestaMonolito(new ExtractorCampos(), null, null, new RepositorioMemoria(),
                null, null);
        Path csv = tmp.resolve("concurrente.csv");
        EscritorResumenCsv escritor = new EscritorResumenCsv(ingesta, csv);
        escritor.iniciar(60);                     // sin filas periodicas durante la prueba
        CountDownLatch salida = new CountDownLatch(1);
        int[] vistas = new int[2];
        Thread[] hilos = new Thread[2];
        for (int i = 0; i < 2; i++) {
            final int n = i;
            hilos[i] = new Thread(() -> {
                try {
                    salida.await();
                    escritor.close();
                    vistas[n] = Files.readAllLines(csv).size();   // al retornar, la fila final ya esta escrita
                } catch (Exception e) {
                    vistas[n] = -1;
                }
            });
            hilos[i].start();
        }
        salida.countDown();
        for (Thread h : hilos) {
            h.join(10_000);
            assertFalse(h.isAlive(), "close() no retorno");
        }
        assertEquals(2, vistas[0], "cabecera + fila final al retornar el hilo 0");
        assertEquals(2, vistas[1], "cabecera + fila final al retornar el hilo 1");
        assertEquals(2, Files.readAllLines(csv).size(), "exactamente una fila final");
        escritor.escribirFila();                  // despues de la final no se agrega nada
        assertEquals(2, Files.readAllLines(csv).size());
    }

    @Test
    void siIniciarFalloCloseNoCreaUnCsvSinCabeceraYRetorna(@TempDir Path tmp) throws Exception {
        IngestaMonolito ingesta = new IngestaMonolito(new ExtractorCampos(), null, null, new RepositorioMemoria(),
                null, null);
        Path archivoComoCarpeta = Files.createFile(tmp.resolve("noEsCarpeta"));
        Path csv = archivoComoCarpeta.resolve("resumen.csv");      // su "carpeta" es un archivo: iniciar() falla
        EscritorResumenCsv escritor = new EscritorResumenCsv(ingesta, csv);
        assertThrows(IOException.class, () -> escritor.iniciar(1));
        escritor.close();                                          // no se cuelga y no escribe la fila final
        assertFalse(Files.exists(csv), "no debe existir un CSV sin cabecera");
        escritor.close();
    }

    @Test
    void eofNoApagaPeroSalirSi() {
        AtomicInteger apagados = new AtomicInteger();
        LectorComandos.leer(new BufferedReader(new StringReader("")), apagados::incrementAndGet);
        assertEquals(0, apagados.get(), "EOF no debe apagar");
        LectorComandos.leer(new BufferedReader(new StringReader("hola\notra cosa\n")), apagados::incrementAndGet);
        assertEquals(0, apagados.get(), "lineas ajenas seguidas de EOF no apagan");
        LectorComandos.leer(new BufferedReader(new StringReader("hola\n salir \nmas\n")), apagados::incrementAndGet);
        assertEquals(1, apagados.get(), "salir apaga una vez");
        assertFalse(apagados.get() > 1);
    }
}
