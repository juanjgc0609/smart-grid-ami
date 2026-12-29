package ami.web;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import ami.cliente.modelo.ModeloRed;
import ami.cliente.red.ConexionServicios;
import ami.cliente.red.RegistroLatencias;
import ami.cliente.red.ServiciosOperador;
import jakarta.annotation.PreDestroy;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Sesiones del navegador: token opaco -> SesionOperador. El token web no es el token del servicio (ese no sale
// del servidor). Una sesion sin uso ni eventos abiertos durante ami.web.inactividad-min se cierra sola.
@Component
public class GestorSesiones {

    private static final SecureRandom AZAR = new SecureRandom();

    private final Map<String, SesionOperador> sesiones = new ConcurrentHashMap<>();
    private final Function<ModeloRed, ServiciosOperador> fabrica;
    private final String modo;
    private final int vigilanciaSeg;
    private final long inactividadMs;
    private final ExecutorService envios = Executors.newSingleThreadExecutor(hilo("web-eventos"));
    private final ScheduledExecutorService vigilancia = Executors.newScheduledThreadPool(2, hilo("web-vigilante"));

    @Autowired
    public GestorSesiones(ConexionIce ice, @Value("${ami.web.inactividad-min:30}") int inactividadMin) {
        this(m -> new ConexionServicios(ice.communicator(), ice.adaptadorCallback(), m, new RegistroLatencias(1)),
                ice.modo(), ice.vigilanciaSeg(), inactividadMin);
    }

    // Para pruebas: la fabrica entrega un doble de ServiciosOperador.
    GestorSesiones(Function<ModeloRed, ServiciosOperador> fabrica, String modo, int vigilanciaSeg, int inactividadMin) {
        this.fabrica = fabrica;
        this.modo = modo;
        this.vigilanciaSeg = vigilanciaSeg;
        this.inactividadMs = TimeUnit.MINUTES.toMillis(Math.max(1, inactividadMin));
    }

    private static ThreadFactory hilo(String nombre) {
        return r -> {
            Thread h = new Thread(r, nombre);
            h.setDaemon(true);
            return h;
        };
    }

    public SesionOperador iniciar(String usuario, String clave) throws ErrorAmi {
        if (usuario == null || usuario.isBlank() || clave == null) {
            throw new IllegalArgumentException("Usuario y clave son obligatorios");
        }
        ModeloRed modelo = new ModeloRed(100);
        String token = nuevoToken();
        SesionOperador s = new SesionOperador(token, modelo, fabrica.apply(modelo), envios, modo);
        s.iniciar(usuario.trim(), clave);
        if (vigilanciaSeg > 0) {
            s.programarRevision(vigilancia.scheduleWithFixedDelay(s::revisar, vigilanciaSeg, vigilanciaSeg,
                    TimeUnit.SECONDS));
        }
        sesiones.put(token, s);
        return s;
    }

    public SesionOperador exigir(String token) throws AccesoDenegado {
        SesionOperador s = token == null ? null : sesiones.get(token);
        if (s == null) {
            throw new AccesoDenegado("Sesion web inexistente o vencida; inicie sesion de nuevo");
        }
        s.tocar();
        return s;
    }

    public void cerrar(String token) {
        SesionOperador s = token == null ? null : sesiones.remove(token);
        if (s != null) {
            s.cerrar();
        }
    }

    public int activas() {
        return sesiones.size();
    }

    @Scheduled(fixedDelay = 1000)
    public void emitirResumenes() {
        for (SesionOperador s : sesiones.values()) {
            s.emitirResumenSiCambio();
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void cerrarInactivas() {
        long ahora = System.currentTimeMillis();
        for (SesionOperador s : sesiones.values()) {
            if (!s.tieneEmisores() && ahora - s.ultimoUso() > inactividadMs) {
                cerrar(s.token());
            }
        }
    }

    @PreDestroy
    public void apagar() {
        for (String t : sesiones.keySet()) {
            cerrar(t);
        }
        vigilancia.shutdownNow();
        envios.shutdownNow();
    }

    private static String nuevoToken() {
        byte[] b = new byte[24];
        AZAR.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
