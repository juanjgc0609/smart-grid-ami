package ami.monolito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Instrumentacion: cada N segundos agrega al CSV una fila con los contadores ACUMULADOS de la ingesta.
 * Un solo hilo (ScheduledExecutorService). Solo lee los contadores (AtomicLong): no toma el candado de orden
 * de la ingesta ni cambia su comportamiento. Al cerrar escribe una fila final (asi hay datos aunque el
 * proceso no pase por un shutdown hook, p. ej. en Windows en segundo plano: las filas periodicas ya estan en disco).
 */
public class EscritorResumenCsv implements AutoCloseable {

    static final String CABECERA = "marcaTiempoMs,iso,lotes,recibidas,aceptadas,rechazadas,eventos,"
            + "cambiosNotificados,lotesFallidos,lecturasEnLotesFallidos";

    private final IngestaMonolito ingesta;
    private final Path archivo;
    private final ScheduledExecutorService hilo = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "resumen-csv");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean iniciado = false; // true cuando iniciar() creo el archivo con su cabecera
    private boolean cerrado = false;          // protegido por this: alguien ya inicio el cierre
    private boolean filaFinalEscrita = false;  // protegido por this: ninguna fila despues de la final
    private final CountDownLatch finalEscrita = new CountDownLatch(1);   // los demas llamadores de close() esperan aqui

    public EscritorResumenCsv(IngestaMonolito ingesta, Path archivo) {
        this.ingesta = ingesta;
        this.archivo = archivo;
    }

    /** Crea la carpeta y el archivo con su cabecera y programa una fila cada `segundos` segundos. */
    public void iniciar(int segundos) throws IOException {
        Path carpeta = archivo.toAbsolutePath().getParent();
        if (carpeta != null) {
            Files.createDirectories(carpeta);
        }
        Files.write(archivo, (CABECERA + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        iniciado = true;                     // solo si la carpeta y la cabecera quedaron escritas
        hilo.scheduleAtFixedRate(this::escribirFila, segundos, segundos, TimeUnit.SECONDS);
    }

    /**
     * Fila periodica. Nunca lanza: una excepcion cancelaria en silencio las siguientes ejecuciones de
     * scheduleAtFixedRate. Tras la fila final ya no escribe nada.
     */
    synchronized void escribirFila() {
        if (filaFinalEscrita) {
            return;
        }
        agregarFila();
    }

    /** Agrega una fila con los contadores de este instante (llamar con el monitor tomado). */
    private void agregarFila() {
        try {
            long ahora = System.currentTimeMillis();
            String fila = ahora + "," + java.time.Instant.ofEpochMilli(ahora)
                    + "," + ingesta.lotes() + "," + ingesta.lecturasRecibidas() + "," + ingesta.lecturasAceptadas()
                    + "," + ingesta.lecturasRechazadas() + "," + ingesta.eventosDetectados()
                    + "," + ingesta.cambiosDeEstadoNotificados() + "," + ingesta.lotesFallidos()
                    + "," + ingesta.lecturasEnLotesFallidos() + System.lineSeparator();
            Files.write(archivo, fila.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {      // IOException o RuntimeException: se avisa y el hilo periodico sigue vivo
            System.err.println("[monolito] no se pudo escribir el resumen CSV: " + e);
        }
    }

    /**
     * Detiene el hilo periodico y escribe la fila final. Se puede llamar varias veces y desde varios hilos:
     * el primero hace el cierre; los demas esperan (latch) a que la fila final este escrita y retornan.
     */
    @Override
    public void close() {
        boolean soyElPrimero;
        synchronized (this) {
            soyElPrimero = !cerrado;
            cerrado = true;
        }
        if (!soyElPrimero) {
            try {
                finalEscrita.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return;
        }
        try {
            hilo.shutdown();
            try {
                // fuera del monitor: la fila periodica en curso necesita el monitor para terminar
                hilo.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            synchronized (this) {
                if (iniciado) {              // si iniciar() fallo no hay cabecera: no se crea un CSV a medias
                    agregarFila();
                }
                filaFinalEscrita = true;    // desde aqui escribirFila() ya no agrega nada
            }
        } finally {
            finalEscrita.countDown();
        }
    }
}
