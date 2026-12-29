package ami.comun.ice;

import SmartGrid.RegistroServiciosPrx;
import com.zeroc.Ice.ObjectPrx;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Broker, lado Server: anuncia los servants de este proceso al Registro. registrar() es idempotente, asi que
 * repetirlo cada Ami.LatidoSeg sirve de latido (si el registro reinicia, se repuebla solo). Si el registro aun
 * no esta, reintenta cada segundo sin ruido. retirar() se llama al apagar: detiene el latido y quita las
 * entradas, para que los clientes no reciban un proxy muerto.
 */
public class AnuncioRegistro {

    private static final long REINTENTO_MS = 1000;       // mientras el registro no responda

    private static final class Entrada {
        final String tipo;
        final ObjectPrx proxy;

        Entrada(String tipo, ObjectPrx proxy) {
            this.tipo = tipo;
            this.proxy = proxy;
        }
    }

    private final RegistroServiciosPrx registro;
    private final String idInstancia;
    private final long latidoMs;
    private final List<Entrada> entradas = new ArrayList<>();      // protegido por this
    private final ScheduledThreadPoolExecutor hilo = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "anuncio-registro");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong registros = new AtomicLong();
    private boolean iniciado;
    private boolean detenido = false;                             // protegido por this
    private boolean habiaFallado = false;                         // solo lo toca el hilo del anuncio

    /**
     * @param registro    proxy del Registro (propiedad Registro.Proxy)
     * @param latidoSeg   cada cuanto se repite el anuncio (Ami.LatidoSeg) [PENDIENTE: calibrar]
     * @param timeoutMs   timeout de cada llamada al registro (Ami.TimeoutLlamadaMs)
     */
    public AnuncioRegistro(RegistroServiciosPrx registro, String idInstancia, int latidoSeg, int timeoutMs) {
        this.registro = timeoutMs > 0 ? registro.ice_invocationTimeout(timeoutMs) : registro;
        this.idInstancia = idInstancia;
        this.latidoMs = Math.max(1, latidoSeg) * 1000L;
        // Al hacer shutdown() el latido ya programado se descarta: awaitTermination no espera el siguiente latido.
        hilo.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        hilo.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }

    /** Anade un servant para anunciar (antes de iniciar). tipo = nombre del tipo, p. ej. "Ingesta" o "ServicioEstadoRed.Interno". */
    public synchronized void agregar(String tipo, ObjectPrx proxy) {
        entradas.add(new Entrada(tipo, proxy));
    }

    /** Primer anuncio inmediato y luego un latido cada latidoSeg. */
    public synchronized void iniciar() {
        if (detenido || iniciado) return;
        iniciado = true;
        hilo.execute(this::latido);
    }

    /** Cuantos registrar() exitosos se han hecho (anuncio + latidos). */
    public long registros() {
        return registros.get();
    }

    private void latido() {
        boolean ok = registrarTodos();
        synchronized (this) {
            if (detenido) {
                return;
            }
            try {
                hilo.schedule(this::latido, ok ? latidoMs : REINTENTO_MS, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.RejectedExecutionException e) {
                // apagando: ya no hay mas latidos
            }
        }
    }

    private boolean registrarTodos() {
        List<Entrada> copia;
        synchronized (this) {
            if (detenido) return false;
            copia = new ArrayList<>(entradas);
        }
        try {
            for (Entrada e : copia) {
                synchronized (this) { if (detenido) return false; }
                registro.registrar(e.tipo, idInstancia, e.proxy);
                // Si se detuvo durante registrar, finalizar el hilo antes del retiro final.
                synchronized (this) {
                    if (detenido) {
                        // El retiro final espera este hilo; no se envian nuevos registros.
                        return false;
                    }
                }
                registros.incrementAndGet();
            }
            if (habiaFallado) {
                System.out.println("[registro] anuncio restablecido: " + idInstancia);
                habiaFallado = false;
            }
            return true;
        } catch (Exception e) {              // registro caido o aun no arrancado: reintenta en silencio
            habiaFallado = true;
            return false;
        }
    }

    /** Detiene el latido y retira todas las entradas del registro. Se puede llamar mas de una vez. */
    public void retirar() {
        List<Entrada> copia;
        synchronized (this) {
            if (detenido) {
                return;
            }
            detenido = true;
            copia = new ArrayList<>(entradas);
        }
        hilo.shutdown();
        try {
            // Espera al anuncio local en curso. Un timeout no prueba que el servidor no lo procesara:
            // sin version de anuncio en Slice queda esa ventana remota (expiracion/latidos la corrigen).
            hilo.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // Presupuesto compartido para no pagar el timeout completo por cada tipo con registro caido.
        long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        for (Entrada e : copia) {
            int restante = (int) TimeUnit.NANOSECONDS.toMillis(limite - System.nanoTime());
            if (restante <= 0) break;
            try {
                registro.ice_invocationTimeout(Math.max(1, restante)).retirar(e.tipo, idInstancia);
            } catch (Exception ex) {
                System.err.println("[registro] no se pudo retirar " + e.tipo + "/" + idInstancia + ": " + ex);
            }
        }
    }
}
