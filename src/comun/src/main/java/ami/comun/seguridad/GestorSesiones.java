package ami.comun.seguridad;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import SmartGrid.Sesion;
import SmartGrid.UsuarioRegistrado;
import ami.comun.persistencia.RepositorioDatos;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Seguridad C13: autentica con usuario y clave (compara el hash SHA-256 con el guardado) y maneja las
 * sesiones activas (token aleatorio -> Sesion). Las zonas de la sesion salen de UsuarioRegistrado.zonas.
 * Lo usan el monolito y, mas adelante, el servicio de acceso de la distribuida.
 * Las sesiones expiran por inactividad: cada validacion exitosa renueva el instante de ultimo uso; una sesion
 * sin uso durante "duracion" se rechaza y se borra en validar(), y al iniciar una sesion nueva se purgan las vencidas
 * (asi el mapa no crece sin limite). El reloj es inyectable para probar la expiracion sin dormir.
 * Limitacion conocida: sin cifrado de transporte la clave viaja en claro por ICE (no se configuro IceSSL).
 */
public class GestorSesiones {

    public static final long DURACION_POR_DEFECTO_MS = 30L * 60 * 1000;      // 30 minutos de inactividad

    /** Una sesion y el instante (ms) de su ultimo uso. */
    private static final class Entrada {
        final Sesion sesion;
        volatile long ultimoUsoMs;

        Entrada(Sesion sesion, long ultimoUsoMs) {
            this.sesion = sesion;
            this.ultimoUsoMs = ultimoUsoMs;
        }
    }

    private final RepositorioDatos repositorio;
    private final long duracionMs;
    private final LongSupplier relojMs;
    private final Map<String, Entrada> sesiones = new ConcurrentHashMap<>();
    private final SecureRandom azar = new SecureRandom();

    public GestorSesiones(RepositorioDatos repositorio) {
        this(repositorio, DURACION_POR_DEFECTO_MS, System::currentTimeMillis);
    }

    /**
     * @param duracionMs inactividad maxima de una sesion (debe ser mayor que 0)
     * @param relojMs    fuente de la hora en ms (System::currentTimeMillis; las pruebas pasan un reloj propio)
     */
    public GestorSesiones(RepositorioDatos repositorio, long duracionMs, LongSupplier relojMs) {
        if (duracionMs <= 0) {
            throw new IllegalArgumentException("La duracion de la sesion debe ser positiva: " + duracionMs);
        }
        this.repositorio = repositorio;
        this.duracionMs = duracionMs;
        this.relojMs = relojMs;
    }

    /** Crea una sesion nueva o lanza AccesoDenegado (usuario desconocido o clave incorrecta: mismo mensaje). */
    public Sesion iniciar(String usuario, String clave) throws AccesoDenegado {
        UsuarioRegistrado u;
        try {
            u = repositorio.buscarUsuario(usuario);
        } catch (AccesoDenegado e) {
            throw new AccesoDenegado("credenciales invalidas");
        } catch (ErrorAmi e) {
            throw new AccesoDenegado("servicio de usuarios no disponible: " + e.razon);
        }
        if (clave == null || !iguales(Hash.sha256Hex(clave), u.claveHash)) {
            throw new AccesoDenegado("credenciales invalidas");
        }
        String token = nuevoToken();
        Sesion s = new Sesion(token, u.usuario, u.rol, u.zonas);
        purgarVencidas();
        sesiones.put(token, new Entrada(s, relojMs.getAsLong()));
        return s;
    }

    /** La sesion del token, o null si no existe, ya se cerro o vencio por inactividad (si vencio, se borra). */
    public Sesion validar(String token) {
        if (token == null) {
            return null;
        }
        Entrada e = sesiones.get(token);
        if (e == null) {
            return null;
        }
        long ahora = relojMs.getAsLong();
        if (vencida(e, ahora)) {
            sesiones.remove(token, e);
            return null;
        }
        e.ultimoUsoMs = ahora;                   // uso valido: renueva la inactividad
        return e.sesion;
    }

    private boolean vencida(Entrada e, long ahora) {
        return ahora - e.ultimoUsoMs >= duracionMs;
    }

    /** Borra todas las sesiones vencidas. */
    private void purgarVencidas() {
        long ahora = relojMs.getAsLong();
        sesiones.values().removeIf(e -> vencida(e, ahora));
    }

    public void cerrar(String token) {
        if (token != null) {
            sesiones.remove(token);
        }
    }

    public int sesionesActivas() {
        return sesiones.size();
    }

    /** 128 bits aleatorios de SecureRandom en hexadecimal: no se puede adivinar. */
    private String nuevoToken() {
        byte[] b = new byte[16];
        azar.nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    /** Comparacion en tiempo constante (no revela cuantos caracteres coinciden). */
    private static boolean iguales(String a, String b) {
        return b != null
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
