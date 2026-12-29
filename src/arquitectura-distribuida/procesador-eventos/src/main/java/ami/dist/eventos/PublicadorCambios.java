package ami.dist.eventos;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import ami.comun.persistencia.RepositorioDatos;
import java.util.*;
import java.util.concurrent.*;

/** Un solo escritor mantiene FIFO. Ante fallo conserva el ultimo cambio de cada transformador. */
public final class PublicadorCambios implements AutoCloseable {
    private final BlockingQueue<EstadoTransformador[]> cola=new LinkedBlockingQueue<>();
    private final Map<String,EstadoTransformador> pendientes=new LinkedHashMap<>(); // solo hilo publicador
    private final RepositorioDatos repositorio;
    private final Localizador<PublicadorEstadoPrx> estado;
    private final MetricasProcesador metricas;
    private final int reintentoMs;
    private final ExecutorService hilo=Executors.newSingleThreadExecutor();
    private volatile boolean cerrado;
    PublicadorCambios(RepositorioDatos repositorio,Localizador<PublicadorEstadoPrx> estado,MetricasProcesador metricas,int reintentoMs) {
        if(reintentoMs<1) throw new IllegalArgumentException("Ami.PublicarReintentoMs debe ser positivo");
        this.repositorio=repositorio;this.estado=estado;this.metricas=metricas;this.reintentoMs=reintentoMs;
    }
    void agregar(EstadoTransformador[] cambios) { if(cambios.length>0) cola.add(cambios); }
    void iniciar() { hilo.execute(this::ejecutar); }
    private void ejecutar() {
        while(!cerrado) {
            try {
                if(pendientes.isEmpty()) {
                    var primero=cola.poll(200,TimeUnit.MILLISECONDS);
                    if(primero==null) continue;
                    combinar(primero);
                }
                if(!publicarPendientes()) Thread.sleep(reintentoMs);
            } catch(InterruptedException e) { Thread.currentThread().interrupt();return; }
            catch(RuntimeException e) {
                // Un error inesperado no debe matar el unico hilo publicador: se registra y se reintenta.
                metricas.erroresInesperados.incrementAndGet();
                System.err.println("[publicador] " + Thread.currentThread().getName() + " error inesperado: " + e);
                try { Thread.sleep(reintentoMs); } catch(InterruptedException i) { Thread.currentThread().interrupt();return; }
            }
        }
    }
    private void combinar(EstadoTransformador[] cambios) { for(var e:cambios) pendientes.put(e.transformerId,e); }
    /** Solo el hilo publicador (o la prueba sin arrancar el hilo) ejecuta este paso. */
    boolean publicarPendientes() {
        // En condiciones normales respeta cada lote FIFO. Solo se combina durante recuperacion.
        if(pendientes.isEmpty()) { var siguiente=cola.poll();if(siguiente!=null) combinar(siguiente); }
        if(pendientes.isEmpty()) return true;
        var cambios=pendientes.values().toArray(EstadoTransformador[]::new);
        try { repositorio.guardarEstados(cambios); }
        catch(ErrorAmi e) { System.err.println("[publicador] fallo guardarEstados; se notifica igual: " + e.razon); }
        try {
            estado.invocarSinReintento(p->{p.publicarCambios(cambios);return null;});
            metricas.cambiosPublicados.addAndGet(cambios.length);pendientes.clear();return true;
        } catch(ErrorAmi | com.zeroc.Ice.LocalException e) {
            metricas.publicacionesFallidas.incrementAndGet();
            EstadoTransformador[] nuevos;while((nuevos=cola.poll())!=null) combinar(nuevos);
            return false;
        }
    }
    @Override public void close() {
        cerrado=true;hilo.shutdownNow();
        try { hilo.awaitTermination(3,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        if(!cola.isEmpty() || !pendientes.isEmpty()) System.err.println("[publicador] cambios sin confirmar al apagar");
    }
}
