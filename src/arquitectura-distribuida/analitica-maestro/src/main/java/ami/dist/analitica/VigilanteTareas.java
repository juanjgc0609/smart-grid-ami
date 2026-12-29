package ami.dist.analitica;
import java.util.concurrent.*;

/** Master-Worker: vigilante de tareas. Cada periodo devuelve a pendientes las tareas asignadas que superaron el plazo. */
public final class VigilanteTareas implements AutoCloseable {
    private final MaestroAnaliticaI maestro;
    private final long timeoutMs;
    private final int maxReintentos;
    private final ScheduledExecutorService hilo=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"vigilante-tareas");t.setDaemon(true);return t;});
    public VigilanteTareas(MaestroAnaliticaI maestro,int periodoSeg,int timeoutTareaSeg,int maxReintentos) {
        if(periodoSeg<1 || timeoutTareaSeg<1 || maxReintentos<0) throw new IllegalArgumentException("VigilanteSeg y TimeoutTareaSeg positivos, MaxReintentosTarea >= 0");
        this.maestro=maestro;this.timeoutMs=timeoutTareaSeg*1000L;this.maxReintentos=maxReintentos;
        hilo.scheduleWithFixedDelay(this::revisar,periodoSeg,periodoSeg,TimeUnit.SECONDS);
    }
    /** Una pasada de revision; las pruebas la llaman directamente con un reloj propio. */
    void revisar() { revisar(System.currentTimeMillis()); }
    void revisar(long ahoraMs) {
        try { maestro.revisarVencidas(ahoraMs,timeoutMs,maxReintentos); }
        catch(RuntimeException e) { System.err.println("[vigilante] error en la revision: " + e); } // una excepcion no debe cancelar la tarea periodica
    }
    @Override public void close() { hilo.shutdownNow(); }
}
