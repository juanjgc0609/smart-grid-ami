package ami.dist.acceso;
import SmartGrid.*;
import ami.comun.seguridad.GestorSesiones;
import com.zeroc.Ice.Current;
import java.util.concurrent.atomic.AtomicLong;

public final class GestorSesionI implements GestorSesion {
    private final GestorSesiones sesiones;
    private final AdministradorAccesos accesos;
    private final AtomicLong iniciadas=new AtomicLong();
    public GestorSesionI(GestorSesiones sesiones,AdministradorAccesos accesos) { this.sesiones=sesiones;this.accesos=accesos; }
    @Override public Sesion iniciarSesion(String usuario,String clave,Current c) throws AccesoDenegado {
        try { var s=sesiones.iniciar(usuario,clave);iniciadas.incrementAndGet();return s; }
        catch(AccesoDenegado e) { accesos.denegar(e.razon);throw e; }
    }
    @Override public void cerrarSesion(String token,Current c) { sesiones.cerrar(token); }
    public long sesionesIniciadas() { return iniciadas.get(); }
}
