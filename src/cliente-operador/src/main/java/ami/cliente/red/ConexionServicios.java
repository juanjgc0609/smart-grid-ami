package ami.cliente.red;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.GestorSesionPrx;
import SmartGrid.ObservadorEstadoPrx;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.RegistroServiciosPrx;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.ServicioAnaliticaPrx;
import SmartGrid.ServicioEstadoRedPrx;
import SmartGrid.ServicioNoDisponible;
import SmartGrid.Sesion;
import ami.cliente.modelo.ModeloRed;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Identity;
import com.zeroc.Ice.LocalException;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

// Capa de red del cliente: unica clase que habla con ICE (proxies, adaptador de callbacks).
// Dos modos (propiedad Cliente.Modo):
//   directo  -> proxies fijos en el .cfg (Sesion.Proxy, EstadoRed.Proxy, Analitica.Proxy): monolito.
//   registro -> pregunta al RegistroServicios (Registro.Proxy) y vuelve a localizar si una llamada falla: distribuida
//               (Broker: el cliente no conoce las direcciones de los servicios).
// El communicator y el adaptador de callbacks los crea y destruye quien usa esta clase.
public class ConexionServicios implements ServiciosOperador {

    // Una llamada remota sobre un proxy de tipo P.
    private interface Llamada<P, R> {
        R ejecutar(P proxy) throws ErrorAmi;
    }

    // Un servicio remoto: sabe localizarse y guarda el proxy ya resuelto.
    private final class Fuente<P extends ObjectPrx> {
        final String tipo;
        final String propiedadDirecta;
        final Function<ObjectPrx, P> convertir;
        volatile P cache;

        Fuente(String tipo, String propiedadDirecta, Function<ObjectPrx, P> convertir) {
            this.tipo = tipo;
            this.propiedadDirecta = propiedadDirecta;
            this.convertir = convertir;
        }

        P obtener() throws ErrorAmi {
            P p = cache;
            if (p != null) {
                return p;
            }
            ObjectPrx base;
            if (modoRegistro) {
                base = registro().localizar(tipo);     // puede lanzar ServicioNoDisponible
            } else {
                String texto = props.getProperty(propiedadDirecta);
                if (texto.isEmpty()) {
                    throw new ServicioNoDisponible("Falta la propiedad " + propiedadDirecta + " en el .cfg");
                }
                base = com.stringToProxy(texto);
            }
            if (base == null) {
                throw new ServicioNoDisponible("El registro no devolvio un proxy para " + tipo);
            }
            p = convertir.apply(base);
            cache = p;
            return p;
        }

        void olvidar() {
            cache = null;
        }
    }

    private final Communicator com;
    private final Properties props;
    private final ObjectAdapter adaptador;
    private final ModeloRed modelo;
    private final RegistroLatencias latencias;
    private final boolean modoRegistro;
    private final int timeoutMs;
    private final Fuente<GestorSesionPrx> fuenteSesion;
    private final Fuente<ServicioEstadoRedPrx> fuenteEstado;
    private final Fuente<ServicioAnaliticaPrx> fuenteAnalitica;
    private RegistroServiciosPrx registroPrx;

    private volatile Sesion sesion;
    private volatile boolean falloEstado = false;   // hubo LocalException con el servicio de estado tras suscribir
    private Identity idObservador;
    private ObservadorEstadoPrx observadorPrx;

    public ConexionServicios(Communicator com, ObjectAdapter adaptador, ModeloRed modelo, RegistroLatencias latencias) {
        this.com = com;
        this.props = com.getProperties();
        this.adaptador = adaptador;
        this.modelo = modelo;
        this.latencias = latencias;
        this.modoRegistro = "registro".equalsIgnoreCase(props.getPropertyWithDefault("Cliente.Modo", "directo"));
        // Timeout de invocacion solo en los proxies de llamadas cortas (sesion, estado, registro). NO en analitica:
        // ejecutarBalanceAnual dura minutos, y por eso no se usa Ice.Override.Timeout global. Asi un servicio
        // colgado o caido no bloquea al vigilante ni a la consola.
        this.timeoutMs = props.getPropertyAsIntWithDefault("Cliente.TimeoutInvocacionMs", 5000);
        this.fuenteSesion = new Fuente<>("GestorSesion", "Sesion.Proxy",
                b -> GestorSesionPrx.uncheckedCast(b.ice_invocationTimeout(timeoutMs)));
        this.fuenteEstado = new Fuente<>("ServicioEstadoRed", "EstadoRed.Proxy",
                b -> ServicioEstadoRedPrx.uncheckedCast(b.ice_invocationTimeout(timeoutMs)));
        this.fuenteAnalitica = new Fuente<>("ServicioAnalitica", "Analitica.Proxy", ServicioAnaliticaPrx::uncheckedCast);
    }

    public Sesion sesion() {
        return sesion;
    }

    private synchronized RegistroServiciosPrx registro() throws ErrorAmi {
        if (registroPrx == null) {
            String texto = props.getProperty("Registro.Proxy");
            if (texto.isEmpty()) {
                throw new ServicioNoDisponible("Falta la propiedad Registro.Proxy en el .cfg");
            }
            registroPrx = RegistroServiciosPrx.uncheckedCast(com.stringToProxy(texto).ice_invocationTimeout(timeoutMs));
        }
        return registroPrx;
    }

    // Ejecuta la llamada; si falla la conexion, olvida el proxy y (en modo registro) vuelve a localizar una vez.
    private <P extends ObjectPrx, R> R invocar(Fuente<P> fuente, Llamada<P, R> llamada) throws ErrorAmi {
        int maximo = modoRegistro ? 2 : 1;
        for (int intento = 1; ; intento++) {
            try {
                return llamada.ejecutar(fuente.obtener());
            } catch (LocalException e) {
                if (fuente == fuenteEstado) {
                    falloEstado = true;
                }
                fuente.olvidar();
                if (intento >= maximo) {
                    throw new ServicioNoDisponible("No se pudo contactar a " + fuente.tipo + " ("
                            + e.getClass().getSimpleName() + ")");
                }
            } catch (ServicioNoDisponible e) {
                fuente.olvidar();
                throw e;
            }
        }
    }

    private Credencial credencial() throws AccesoDenegado {
        Sesion s = sesion;
        if (s == null) {
            throw new AccesoDenegado("No hay sesion iniciada");
        }
        // Las zonas las rellena el servicio (acceso/monolito), nunca el cliente.
        return new Credencial(s.token, new String[0]);
    }

    @Override
    public Sesion iniciarSesion(String usuario, String clave) throws ErrorAmi {
        Sesion s = invocar(fuenteSesion, p -> p.iniciarSesion(usuario, clave));
        sesion = s;
        return s;
    }

    @Override
    public EstadoTransformador[] suscribir() throws ErrorAmi {
        Credencial c = credencial();
        if (observadorPrx == null) {
            ObservadorEstadoI servant = new ObservadorEstadoI(sesion.usuario, modelo, latencias);
            ObjectPrx base = adaptador.addWithUUID(servant);
            idObservador = base.ice_getIdentity();
            observadorPrx = ObservadorEstadoPrx.uncheckedCast(base);
        }
        // se limpia justo antes de cada intento: un fallo posterior (o de un intento previo no) la vuelve a levantar
        return invocar(fuenteEstado, p -> {
            falloEstado = false;
            return p.suscribir(c, observadorPrx);
        });
    }

    @Override
    public boolean suscripcionVigente() {
        return !falloEstado;
    }

    @Override
    public EstadoTransformador[] consultarEstado() throws ErrorAmi {
        Credencial c = credencial();
        return invocar(fuenteEstado, p -> p.consultarEstado(c));
    }

    @Override
    public CompletableFuture<ResultadoAnalitica> ejecutarBalanceAnual(ParametrosAnalitica parametros) {
        try {
            Credencial c = credencial();
            ServicioAnaliticaPrx prx = fuenteAnalitica.obtener();
            // Invocacion asincrona de ICE: el hilo que llama no espera el resultado.
            return prx.ejecutarBalanceAnualAsync(c, parametros).handle((resultado, error) -> {
                if (error == null) {
                    return resultado;
                }
                Throwable causa = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                if (causa instanceof LocalException) {
                    fuenteAnalitica.olvidar();   // la proxima vez se vuelve a localizar
                    causa = new ServicioNoDisponible("No se pudo contactar a ServicioAnalitica ("
                            + causa.getClass().getSimpleName() + ")");
                }
                throw new CompletionException(causa);
            });
        } catch (ErrorAmi | LocalException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public BalanceTransformador[] consultarBalance(String idCorrida, int mes) throws ErrorAmi {
        Credencial c = credencial();
        return invocar(fuenteAnalitica, p -> p.consultarBalance(c, idCorrida, mes));
    }

    @Override
    public void cerrar() {
        Sesion s = sesion;
        try {
            if (observadorPrx != null) {
                ObservadorEstadoPrx obs = observadorPrx;
                invocar(fuenteEstado, p -> {
                    p.cancelar(obs);
                    return null;
                });
            }
        } catch (ErrorAmi | RuntimeException e) {
            // best effort
        }
        if (idObservador != null) {
            try {
                adaptador.remove(idObservador);
            } catch (RuntimeException e) {
                // adaptador ya destruido
            }
            idObservador = null;
            observadorPrx = null;
        }
        if (s != null) {
            try {
                invocar(fuenteSesion, p -> {
                    p.cerrarSesion(s.token);
                    return null;
                });
            } catch (ErrorAmi | RuntimeException e) {
                // best effort
            }
        }
        sesion = null;
    }
}
