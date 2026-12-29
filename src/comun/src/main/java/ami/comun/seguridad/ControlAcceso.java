package ami.comun.seguridad;

import SmartGrid.AccesoDenegado;
import SmartGrid.Credencial;
import SmartGrid.EstadoTransformador;
import SmartGrid.Rol;
import SmartGrid.Sesion;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Seguridad C14: autoriza cada llamada. Dada una credencial (token) y un rol minimo devuelve la Sesion o
 * lanza AccesoDenegado. Orden de roles: Operador menor que Analista menor que Administrador.
 * IGNORA Credencial.zonas: las zonas validas son siempre las de la sesion guardada en el servidor.
 */
public class ControlAcceso {

    private final GestorSesiones sesiones;

    public ControlAcceso(GestorSesiones sesiones) {
        this.sesiones = sesiones;
    }

    public Sesion exigir(Credencial c, Rol minimo) throws AccesoDenegado {
        if (c == null) {
            throw new AccesoDenegado("credencial ausente");
        }
        return exigir(c.token, minimo);
    }

    public Sesion exigir(String token, Rol minimo) throws AccesoDenegado {
        Sesion s = sesiones.validar(token);
        if (s == null) {
            throw new AccesoDenegado("sesion invalida o cerrada");
        }
        if (s.rol.ordinal() < minimo.ordinal()) {
            throw new AccesoDenegado("el rol " + s.rol + " no alcanza el rol minimo " + minimo);
        }
        return s;
    }

    /** Deja solo los estados de las zonas dadas. */
    public static EstadoTransformador[] filtrarPorZonas(EstadoTransformador[] estados, String[] zonas) {
        Set<String> permitidas = new HashSet<>(Arrays.asList(zonas));
        List<EstadoTransformador> salida = new ArrayList<>();
        for (EstadoTransformador e : estados) {
            if (permitidas.contains(e.zona)) {
                salida.add(e);
            }
        }
        return salida.toArray(new EstadoTransformador[0]);
    }
}
