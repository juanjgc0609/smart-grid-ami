package ami.dist.acceso;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.LocalException;

public final class ProxyAccesoEstadoRed implements ServicioEstadoRed {
    private final AdministradorAccesos accesos;
    private final Localizador<ServicioEstadoRedPrx> estado;
    public ProxyAccesoEstadoRed(AdministradorAccesos accesos,Localizador<ServicioEstadoRedPrx> estado) { this.accesos=accesos;this.estado=estado; }
    @Override public EstadoTransformador[] suscribir(Credencial c,ObservadorEstadoPrx obs,Current actual) throws AccesoDenegado {
        var interna=accesos.exigir(c,Rol.Operador);
        if(obs==null) throw new AccesoDenegado("observador ausente");
        try { accesos.delegada();return estado.invocarSinReintento(p->p.suscribir(interna,obs)); }
        catch(AccesoDenegado e) { throw e; }
        catch(ErrorAmi | LocalException e) { throw new AccesoDenegado("estado de red no disponible"); }
    }
    @Override public void cancelar(ObservadorEstadoPrx obs,Current actual) {
        // Slice no recibe Credencial en cancelar: conserva esa limitacion del contrato.
        try { accesos.delegada();estado.invocar(p->{p.cancelar(obs);return null;}); }
        catch(ErrorAmi | LocalException e) { System.err.println("[acceso] no se pudo cancelar suscripcion: " + e); }
    }
    @Override public EstadoTransformador[] consultarEstado(Credencial c,Current actual) throws AccesoDenegado {
        var interna=accesos.exigir(c,Rol.Operador);
        try { accesos.delegada();return estado.invocar(p->p.consultarEstado(interna)); }
        catch(AccesoDenegado e) { throw e; }
        catch(ErrorAmi | LocalException e) { throw new AccesoDenegado("estado de red no disponible"); }
    }
}
