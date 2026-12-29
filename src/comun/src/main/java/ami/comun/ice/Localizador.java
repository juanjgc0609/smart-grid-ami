package ami.comun.ice;

import SmartGrid.ErrorAmi;
import SmartGrid.RegistroServiciosPrx;
import SmartGrid.ServicioNoDisponible;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.LocalException;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Broker, lado Client (client-side proxy): encuentra el servicio de un tipo preguntando al Registro. Lo unico fijo
 * es Registro.Proxy. Guarda el proxy y vuelve a localizar cada Ami.RelocalizarSeg (asi se reparte la carga
 * entre instancias, pues el registro responde por turnos) o apenas una llamada falla con LocalException.
 * Las consultas remotas al registro se hacen fuera del candado. Un solo hilo refresca el cache;
 * los demas siguen usando el proxy disponible. Sin cache inicial esperan ese primer resultado.
 * invocar e invocarSinTimeout reintentan una vez SOLO operaciones seguras:
 * registrarEnBandeja, marcarProcesadas, pendientesBandeja, guardarEstados, obtenerTopologia,
 * buscarUsuario, guardarResultado, consultarBalance, guardarReporte, registrar, retirar, localizar,
 * localizarTodos, cancelar, consultarEstado, cerrarSesion, entregarResultado, reportarFallo,
 * profundidad y entregar de ReceptorConfiable. guardarEventosCriticos es idempotente en efectos,
 * pero su retorno cambia al repetir: para decidir cambios de estado debe usarse SIN reintento.
 * Nunca reintentar guardarLecturas, guardarEventos, encolar, recibirLote, publicarCambios,
 * iniciarSesion, suscribir, iniciar del trabajador, pedirTareas, tomar ni ejecutarBalanceAnual.
 * Estas variantes controlan reintentos de esta clase; para evitar tambien los del runtime ICE en
 * guardarEventosCriticos, configurar Ice.RetryIntervals=-1 en el communicator consumidor.
 * Para estas operaciones usar invocarSinReintento; para ejecutarBalanceAnual usar
 * invocarSinTimeoutSinReintento. Timeout por proxy: Ami.TimeoutLlamadaMs.
 *
 * @param <P> el tipo del proxy tipado, p. ej. RepositorioDatosRedPrx
 */
public class Localizador<P extends ObjectPrx> {

    /** Una llamada remota sobre el proxy tipado (puede lanzar las excepciones de Slice). */
    @FunctionalInterface
    public interface Llamada<P, R> {
        R ejecutar(P proxy) throws ErrorAmi;
    }

    private final RegistroServiciosPrx registro;
    private final String tipo;
    private final Function<ObjectPrx, P> conversion;     // normalmente XxxPrx::uncheckedCast
    private final long relocalizarMs;
    private final int timeoutMs;
    private final LongSupplier relojMs;

    private final AtomicBoolean localizando = new AtomicBoolean();
    private boolean invalidado;
    private ObjectPrx base;                // protegido por this: el proxy tal como lo dio el registro
    private P proxyConTimeout;             // protegido por this
    private long localizadoEn;             // protegido por this
    private long relocalizaciones = 0;     // protegido por this

    public Localizador(RegistroServiciosPrx registro, String tipo, Function<ObjectPrx, P> conversion,
                       int relocalizarSeg, int timeoutMs) {
        this(registro, tipo, conversion, relocalizarSeg, timeoutMs, System::currentTimeMillis);
    }

    /** Con reloj inyectable (para las pruebas). */
    Localizador(RegistroServiciosPrx registro, String tipo, Function<ObjectPrx, P> conversion,
                int relocalizarSeg, int timeoutMs, LongSupplier relojMs) {
        this.registro = timeoutMs > 0 ? registro.ice_invocationTimeout(timeoutMs) : registro;
        this.tipo = tipo;
        this.conversion = conversion;
        this.relocalizarMs = Math.max(1, relocalizarSeg) * 1000L;
        this.timeoutMs = timeoutMs;
        this.relojMs = relojMs;
    }

    /** Proxy del Registro desde la propiedad Registro.Proxy; null si la propiedad no esta. */
    public static RegistroServiciosPrx registroDe(Communicator com) {
        ObjectPrx p = com.propertyToProxy("Registro.Proxy");
        return p == null ? null : RegistroServiciosPrx.uncheckedCast(p);
    }

    /** Fabrica con las propiedades Registro.Proxy, Ami.RelocalizarSeg (30) y Ami.TimeoutLlamadaMs (2000) [PENDIENTE: calibrar]. */
    public static <P extends ObjectPrx> Localizador<P> desde(Communicator com, String tipo,
                                                              Function<ObjectPrx, P> conversion) {
        RegistroServiciosPrx registro = registroDe(com);
        if (registro == null) {
            throw new IllegalStateException("Falta la propiedad Registro.Proxy");
        }
        Properties props = com.getProperties();
        return new Localizador<>(registro, tipo, conversion,
                props.getPropertyAsIntWithDefault("Ami.RelocalizarSeg", 30),
                props.getPropertyAsIntWithDefault("Ami.TimeoutLlamadaMs", 2000));
    }

    /** Refresca si vence el intervalo; con cache no bloquea a los otros consumidores. */
    public P proxy() throws ServicioNoDisponible {
        return obtener(false, null);
    }

    public P relocalizar() throws ServicioNoDisponible {
        return obtener(true, null);
    }

    private P obtener(boolean forzar, P fallido) throws ServicioNoDisponible {
        synchronized (this) {
            if (fallido != null && proxyConTimeout != fallido) return proxyConTimeout;
            if (!forzar && base != null && !invalidado && relojMs.getAsLong() - localizadoEn < relocalizarMs)
                return proxyConTimeout;
            if (!localizando.compareAndSet(false, true)) {
                if (base != null && !invalidado) return proxyConTimeout;
                while (localizando.get()) {
                    try { wait(); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ServicioNoDisponible("localizacion interrumpida de " + tipo);
                    }
                }
                if (base != null && !invalidado) return proxyConTimeout;
                throw new ServicioNoDisponible("sin proxy disponible de " + tipo);
            }
            relocalizaciones++;
        }
        try {
            ObjectPrx nuevo = registro.localizar(tipo);
            if (nuevo == null) throw new ServicioNoDisponible("sin instancias de " + tipo);
            P convertido = conversion.apply(timeoutMs > 0 ? nuevo.ice_invocationTimeout(timeoutMs) : nuevo);
            synchronized (this) {
                base = nuevo;
                proxyConTimeout = convertido;
                invalidado = false;
                localizadoEn = relojMs.getAsLong();
                return convertido;
            }
        } catch (LocalException | ServicioNoDisponible e) {
            synchronized (this) {
                localizadoEn = relojMs.getAsLong();
                if (!forzar && base != null && !invalidado) return proxyConTimeout;
            }
            throw new ServicioNoDisponible("registro no disponible para localizar " + tipo);
        } finally {
            synchronized (this) { localizando.set(false); notifyAll(); }
        }
    }

    private synchronized void invalidar(P fallido) {
        if (proxyConTimeout == fallido) invalidado = true;
    }

    /** Cuantas veces se pregunto al registro (para las pruebas y las metricas). */
    public synchronized long relocalizaciones() {
        return relocalizaciones;
    }

    /** Todas las instancias registradas de este tipo (p. ej. los trabajadores). Lista vacia si no hay ninguna. */
    public List<P> todos() throws ServicioNoDisponible {
        try {
            List<P> lista = new ArrayList<>();
            for (ObjectPrx o : registro.localizarTodos(tipo)) {
                lista.add(conversion.apply(timeoutMs > 0 ? o.ice_invocationTimeout(timeoutMs) : o));
            }
            return lista;
        } catch (LocalException e) {
            throw new ServicioNoDisponible("registro no disponible para localizar " + tipo);
        }
    }

    /** Reintenta una vez; solo para las operaciones seguras indicadas en el javadoc de clase. */
    public <R> R invocar(Llamada<P, R> llamada) throws ErrorAmi {
        return ejecutar(llamada, false, true);
    }

    /** Reintento para operaciones seguras largas; nunca para ejecutarBalanceAnual. */
    public <R> R invocarSinTimeout(Llamada<P, R> llamada) throws ErrorAmi {
        return ejecutar(llamada, true, true);
    }

    public <R> R invocarSinReintento(Llamada<P, R> llamada) throws ErrorAmi {
        return ejecutar(llamada, false, false);
    }

    public <R> R invocarSinTimeoutSinReintento(Llamada<P, R> llamada) throws ErrorAmi {
        return ejecutar(llamada, true, false);
    }

    private <R> R ejecutar(Llamada<P, R> llamada, boolean sinTimeout, boolean reintentar) throws ErrorAmi {
        P p = proxy();
        try {
            return llamada.ejecutar(sinTimeout ? conversion.apply(p.ice_invocationTimeout(-1)) : p);
        } catch (LocalException e) {
            invalidar(p);
            if (!reintentar) throw e;
            P nuevo = obtener(true, p);
            try {
                return llamada.ejecutar(sinTimeout ? conversion.apply(nuevo.ice_invocationTimeout(-1)) : nuevo);
            } catch (LocalException segundo) {
                invalidar(nuevo);
                throw segundo;
            }
        }
    }
}
