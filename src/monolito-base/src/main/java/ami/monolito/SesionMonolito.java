package ami.monolito;

import SmartGrid.AccesoDenegado;
import SmartGrid.GestorSesion;
import SmartGrid.Sesion;
import ami.comun.seguridad.GestorSesiones;
import com.zeroc.Ice.Current;

/** Servant de GestorSesion (C13): delega en GestorSesiones, que vive en comun y es el mismo de la distribuida. */
public class SesionMonolito implements GestorSesion {

    private final GestorSesiones sesiones;

    public SesionMonolito(GestorSesiones sesiones) {
        this.sesiones = sesiones;
    }

    @Override
    public Sesion iniciarSesion(String usuario, String clave, Current current) throws AccesoDenegado {
        return sesiones.iniciar(usuario, clave);
    }

    @Override
    public void cerrarSesion(String token, Current current) {
        sesiones.cerrar(token);
    }
}
