package ami.comun.metricas;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Instrumentacion de cualquier servicio: cada N segundos agrega al CSV una fila con los contadores ACUMULADOS
 * (cada columna es un LongSupplier que solo lee un AtomicLong: no toma candados del servicio). Al cerrar escribe
 * una fila final. Generaliza EscritorResumenCsv del monolito. Un solo hilo (ScheduledExecutorService).
 * Reglas: la tarea periodica nunca lanza (si lanzara, scheduleAtFixedRate se cancelaria en silencio); close() se
 * puede llamar desde varios hilos; hay exactamente una fila final y ninguna fila despues; si iniciar() fallo
 * (no hay cabecera) no se escribe fila final.
 */
public class EscritorMetricasCsv implements AutoCloseable {

    private static final DateTimeFormatter SELLO = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path archivo;
    private final Map<String, LongSupplier> contadores;
    private final ScheduledExecutorService hilo = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "metricas-csv");
        t.setDaemon(true);
        return t;
    });
    private boolean iniciado = false;          // protegido por this: la cabecera ya esta escrita
    private boolean cerrado = false;           // protegido por this: alguien ya inicio el cierre
    private boolean filaFinalEscrita = false;  // protegido por this: ninguna fila despues de la final
    private final CountDownLatch cierreTerminado = new CountDownLatch(1);   // los demas llamadores de close() esperan aqui

    public EscritorMetricasCsv(Path archivo, LinkedHashMap<String, LongSupplier> contadores) {
        this.archivo = archivo;
        this.contadores = new LinkedHashMap<>(contadores);      // copia: el orden de las columnas queda fijo
    }

    /** Nombre estandar del archivo: &lt;servicio&gt;-&lt;idInstancia&gt;-&lt;sello&gt;.csv dentro de la carpeta. */
    public static Path archivoPara(Path carpeta, String servicio, String idInstancia) {
        String limpio = (servicio + "-" + idInstancia).replaceAll("[^A-Za-z0-9._-]", "_");
        return carpeta.resolve(limpio + "-" + LocalDateTime.now().format(SELLO) + ".csv");
    }

    /** Crea la carpeta y el archivo con su cabecera y programa una fila cada `segundos` segundos. */
    public synchronized void iniciar(int segundos) throws IOException {
        if (iniciado || cerrado) {
            throw new IllegalStateException("el escritor ya fue iniciado o cerrado");
        }
        Path carpeta = archivo.toAbsolutePath().getParent();
        if (carpeta != null) {
            Files.createDirectories(carpeta);
        }
        Files.write(archivo, (cabecera() + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        iniciado = true;                       // solo si la cabecera quedo escrita
        hilo.scheduleAtFixedRate(this::escribirFila, segundos, segundos, TimeUnit.SECONDS);
    }

    public Path archivo() {
        return archivo;
    }

    private String cabecera() {
        return "marcaTiempoMs,iso," + String.join(",", contadores.keySet());
    }

    /** Fila periodica. Nunca lanza. Tras la fila final ya no escribe nada. */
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
            StringBuilder fila = new StringBuilder().append(ahora).append(',').append(Instant.ofEpochMilli(ahora));
            for (LongSupplier c : contadores.values()) {
                long valor;
                try {
                    valor = c.getAsLong();
                } catch (Exception e) {
                    valor = -1;                // un contador roto no tumba la fila
                }
                fila.append(',').append(valor);
            }
            fila.append(System.lineSeparator());
            Files.write(archivo, fila.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {      // IOException o RuntimeException: se avisa y el hilo periodico sigue vivo
            System.err.println("[metricas] no se pudo escribir " + archivo + ": " + e);
        }
    }

    /**
     * Detiene el hilo periodico y escribe la fila final. Se puede llamar varias veces y desde varios hilos:
     * el primero hace el cierre; los demas esperan (latch) a que termine y retornan.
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
                cierreTerminado.await();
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
                if (iniciado) {                // sin cabecera no hay archivo valido: no se escribe fila final
                    agregarFila();
                }
                filaFinalEscrita = true;       // desde aqui escribirFila() ya no agrega nada
            }
        } finally {
            cierreTerminado.countDown();
        }
    }
}
