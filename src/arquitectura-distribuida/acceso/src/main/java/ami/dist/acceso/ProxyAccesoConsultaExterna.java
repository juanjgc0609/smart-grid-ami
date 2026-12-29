package ami.dist.acceso;

import SmartGrid.AccesoDenegado;
import SmartGrid.ConsultaExterna;
import SmartGrid.ConsultaExternaPrx;
import SmartGrid.ConsumoMensual;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.IndiceCalidad;
import SmartGrid.Rol;
import ami.comun.ice.Localizador;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.LocalException;
import java.util.Arrays;

/**
 * Proxy de proteccion (R14): intercepta la consulta del tercero externo.
 * 1. Valida la sesion con el control de acceso (C13/C14); las zonas salen de la sesion guardada (C15), no del cliente.
 * 2. Si la zona pedida no esta entre las zonas de la sesion, deniega y NO llama al RealSubject.
 * 3. Si pasa, delega en ConsultaExternaI (RealSubject, anunciado como ConsultaExterna.Interno), que se localiza por el Broker.
 */
public final class ProxyAccesoConsultaExterna implements ConsultaExterna {

    private final AdministradorAccesos accesos;
    private final Localizador<ConsultaExternaPrx> consulta;

    public ProxyAccesoConsultaExterna(AdministradorAccesos accesos, Localizador<ConsultaExternaPrx> consulta) {
        this.accesos = accesos;
        this.consulta = consulta;
    }

    @Override
    public IndiceCalidad[] consultarIndices(Credencial c, String zona, int mesDesde, int mesHasta, Current actual)
            throws AccesoDenegado, ErrorAmi {
        Credencial interna = autorizar(c, zona);
        try {
            accesos.delegada();
            return consulta.invocar(p -> p.consultarIndices(interna, zona, mesDesde, mesHasta));
        } catch (LocalException e) {
            throw new ErrorAmi("consulta externa no disponible");
        }
    }

    @Override
    public ConsumoMensual[] consultarHistorialConsumo(Credencial c, String zona, int mesDesde, int mesHasta,
                                                      Current actual) throws AccesoDenegado, ErrorAmi {
        Credencial interna = autorizar(c, zona);
        try {
            accesos.delegada();
            return consulta.invocar(p -> p.consultarHistorialConsumo(interna, zona, mesDesde, mesHasta));
        } catch (LocalException e) {
            throw new ErrorAmi("consulta externa no disponible");
        }
    }

    /** Sesion valida y zona propia; devuelve la credencial con las zonas de la sesion (no las del cliente). */
    private Credencial autorizar(Credencial c, String zona) throws AccesoDenegado {
        Credencial interna = accesos.exigir(c, Rol.Operador);
        if (zona == null || !Arrays.asList(interna.zonas).contains(zona)) {
            accesos.denegar("zona no permitida: " + zona);
            throw new AccesoDenegado("zona no permitida para la sesion: " + zona);
        }
        return interna;
    }
}
