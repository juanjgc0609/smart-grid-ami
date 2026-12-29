package ami.dist.estado;
import SmartGrid.*;
import ami.comun.estado.TableroEstado;
import com.zeroc.Ice.Current;

/** Sujeto interno: confia en las zonas puestas por acceso. Restringir su alcance en el despliegue. */
public final class ServicioEstadoRedI implements ServicioEstadoRed {
    private final TableroEstado tablero;
    public ServicioEstadoRedI(TableroEstado tablero) { this.tablero=tablero; }
    private String[] zonas(Credencial c) throws AccesoDenegado {
        if(c==null || c.zonas==null) throw new AccesoDenegado("credencial ausente");return c.zonas;
    }
    @Override public EstadoTransformador[] suscribir(Credencial c,ObservadorEstadoPrx obs,Current actual) throws AccesoDenegado {
        if(obs==null) throw new AccesoDenegado("observador ausente");return tablero.suscribir(obs,zonas(c));
    }
    @Override public void cancelar(ObservadorEstadoPrx obs,Current actual) { tablero.cancelar(obs); }
    @Override public EstadoTransformador[] consultarEstado(Credencial c,Current actual) throws AccesoDenegado { return tablero.consultar(zonas(c)); }
}
