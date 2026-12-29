package ami.comun.estado;

import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstadoPrx;
import com.zeroc.Ice.Identity;
import com.zeroc.Ice.LocalException;
import com.zeroc.Ice.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Observer + Thread Pool (distribuida): entrega las notificaciones desde un pool FIJO de hilos, asi el hilo que
 * publica (el servicio de estado de red) nunca espera a un cliente lento. Cada tarea hace la llamada sincrona
 * estadoCambiado con ice_invocationTimeout, fuera de cualquier candado del TableroEstado.
 *
 * Orden: el pool son N ejecutores de UN hilo cada uno, y cada observador queda asignado SIEMPRE al mismo hilo
 * (reparto por turnos la primera vez que aparece). Asi las entregas a un mismo observador salen en el orden en
 * que se publicaron, y un observador lento solo retrasa a los observadores de su mismo hilo. Con un pool
 * compartido de N hilos dos cambios del mismo observador podrian cruzarse.
 *
 * Fallo: si la llamada falla (observador caido o timeout) se ejecuta alFallar (el tablero lo retira) y las
 * entregas que ese observador tenia en cola se saltan. Una "epoca" por observador distingue las entregas
 * viejas de las de una nueva suscripcion con la misma identidad.
 * Las colas no tienen tope: cada entrega esta acotada por el timeout y el primer fallo vacia el resto.
 */
public class EntregadorEnPool implements Entregador {

    private final ExecutorService[] hilos;
    private final int timeoutMs;
    private final AtomicInteger siguiente = new AtomicInteger();
    private final ConcurrentHashMap<Identity, Integer> hiloDe = new ConcurrentHashMap<>();   // observador -> hilo
    private final ConcurrentHashMap<Identity, Integer> epocas = new ConcurrentHashMap<>();   // sube con cada fallo
    private final AtomicLong enviadas = new AtomicLong();
    private final AtomicLong fallidas = new AtomicLong();
    private final AtomicLong retiradas = new AtomicLong();
    private final AtomicLong saltadas = new AtomicLong();

    /**
     * @param cantidadHilos Ami.HilosNotificador [PENDIENTE: calibrar]
     * @param timeoutMs     Ami.TimeoutObservadorMs (2000 en el monolito)
     */
    public EntregadorEnPool(int cantidadHilos, int timeoutMs) {
        int n = Math.max(1, cantidadHilos);
        this.timeoutMs = timeoutMs;
        this.hilos = new ExecutorService[n];
        for (int i = 0; i < n; i++) {
            String nombre = "entregador-" + i;
            hilos[i] = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, nombre);
                t.setDaemon(true);
                return t;
            });
        }
    }

    /** Lee Ami.HilosNotificador (por defecto 4 [PENDIENTE: calibrar]) y Ami.TimeoutObservadorMs (2000). */
    public static EntregadorEnPool desde(Properties props) {
        return new EntregadorEnPool(props.getPropertyAsIntWithDefault("Ami.HilosNotificador", 4),
                props.getPropertyAsIntWithDefault("Ami.TimeoutObservadorMs", 2000));
    }

    @Override
    public void entregar(ObservadorEstadoPrx observador, EstadoTransformador[] cambios, Runnable alFallar) {
        Identity id = observador.ice_getIdentity();
        int hilo = hiloDe.computeIfAbsent(id, k -> Math.floorMod(siguiente.getAndIncrement(), hilos.length));
        int epoca = epocas.getOrDefault(id, 0);
        try {
            hilos[hilo].execute(() -> entregarAhora(observador, id, epoca, cambios, alFallar));
        } catch (RejectedExecutionException e) {
            // el pool ya se cerro (apagando): no hay a quien entregar
        }
    }

    private void entregarAhora(ObservadorEstadoPrx observador, Identity id, int epoca,
                               EstadoTransformador[] cambios, Runnable alFallar) {
        if (epocas.getOrDefault(id, 0) != epoca) {
            saltadas.incrementAndGet();                // este observador ya fallo: la entrega vieja se salta
            return;
        }
        try {
            observador.ice_invocationTimeout(timeoutMs).estadoCambiado(cambios);
            enviadas.incrementAndGet();
        } catch (LocalException e) {
            if (!epocas.replace(id, epoca, epoca + 1)) {
                if (epoca != 0 || epocas.putIfAbsent(id, 1) != null) return;
            }
            fallidas.incrementAndGet();
            // Invalida las entregas en cola de este observador
            retiradas.incrementAndGet();
            alFallar.run();
        }
    }

    public long notificacionesEnviadas() {
        return enviadas.get();
    }

    public long notificacionesFallidas() {
        return fallidas.get();
    }

    public long observadoresRetirados() {
        return retiradas.get();
    }

    /** Entregas en cola que se descartaron porque su observador ya habia fallado. */
    public long entregasSaltadas() {
        return saltadas.get();
    }

    /** Cierra el pool: termina las entregas en curso y espera un poco. Se puede llamar varias veces. */
    public void cerrar() {
        for (ExecutorService e : hilos) {
            e.shutdownNow();
        }
        for (ExecutorService e : hilos) {
            try {
                e.awaitTermination(3, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        hiloDe.clear();
        epocas.clear();
    }
}
