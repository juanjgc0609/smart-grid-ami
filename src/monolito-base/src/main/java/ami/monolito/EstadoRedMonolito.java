package ami.monolito;

import SmartGrid.AccesoDenegado;
import SmartGrid.Credencial;
import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstadoPrx;
import SmartGrid.Rol;
import SmartGrid.ServicioEstadoRed;
import SmartGrid.Sesion;
import ami.comun.estado.TableroEstado;
import ami.comun.seguridad.ControlAcceso;
import com.zeroc.Ice.Current;

/**
 * Observer (Subject) en el monolito: servant de ServicioEstadoRed.
 * Autoriza con ControlAcceso (las zonas salen de la sesion guardada, no de la Credencial que manda el cliente)
 * y delega en TableroEstado, que guarda la foto y la lista de observadores.
 */
public class EstadoRedMonolito implements ServicioEstadoRed {

    private final TableroEstado tablero;
    private final ControlAcceso control;

    public EstadoRedMonolito(TableroEstado tablero, ControlAcceso control) {
        this.tablero = tablero;
        this.control = control;
    }

    @Override
    public EstadoTransformador[] suscribir(Credencial c, ObservadorEstadoPrx obs, Current current)
            throws AccesoDenegado {
        Sesion s = control.exigir(c, Rol.Operador);
        if (obs == null) {
            throw new AccesoDenegado("observador ausente");
        }
        return tablero.suscribir(obs, s.zonas);          // registra y calcula la foto bajo el mismo candado
    }

    @Override
    public void cancelar(ObservadorEstadoPrx obs, Current current) {
        tablero.cancelar(obs);
    }

    @Override
    public EstadoTransformador[] consultarEstado(Credencial c, Current current) throws AccesoDenegado {
        Sesion s = control.exigir(c, Rol.Operador);
        return tablero.consultar(s.zonas);
    }
}
