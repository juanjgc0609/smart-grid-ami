package ami.dist.registro;

import java.util.concurrent.*;

/** Un hilo propio para limpiar el registro aunque no lleguen consultas. */
final class PurgaVencidos implements AutoCloseable {
    private final ScheduledExecutorService hilo=Executors.newSingleThreadScheduledExecutor();
    PurgaVencidos(RegistroServiciosI registro) {
        hilo.scheduleWithFixedDelay(registro::purgar,1,1,TimeUnit.SECONDS);
    }
    @Override public void close() {
        hilo.shutdownNow();
        try { hilo.awaitTermination(2,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
