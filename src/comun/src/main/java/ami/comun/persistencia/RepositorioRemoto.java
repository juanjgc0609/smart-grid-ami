package ami.comun.persistencia;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.RepositorioDatosRedPrx;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.SenalCritica;
import SmartGrid.ServicioNoDisponible;
import SmartGrid.Topologia;
import SmartGrid.UsuarioRegistrado;
import ami.comun.ice.Localizador;
import com.zeroc.Ice.LocalException;

/**
 * Client-side proxy del repositorio: un RepositorioDatos que, en vez de tocar la base, llama por ICE al servicio
 * repositorio (lo encuentra con el Localizador). Es lo contrario de RepositorioDatosRedI. Asi las clases que ya
 * dependen de la interfaz RepositorioDatos (GestorSesiones, por ejemplo) se reutilizan sin cambios en los servicios
 * que no abren JDBC. Las operaciones seguras relocalizan y reintentan una vez. guardarLecturas, guardarEventos
 * y guardarEventosCriticos no reintentan: las dos primeras insertan sin deduplicar y el retorno de la tercera
 * cambia al repetirla. En el procesador se desactiva tambien Ice.RetryIntervals, pues Slice marca esa tercera
 * operacion idempotent. Ante indisponibilidad lanza ErrorAmi("repositorio no disponible").
 * cargarTopologia no existe a distancia.
 */
public class RepositorioRemoto implements RepositorioDatos {

    private final Localizador<RepositorioDatosRedPrx> localizador;

    public RepositorioRemoto(Localizador<RepositorioDatosRedPrx> localizador) {
        this.localizador = localizador;
    }

    private <R> R llamar(Localizador.Llamada<RepositorioDatosRedPrx, R> llamada) throws ErrorAmi {
        try {
            return localizador.invocar(llamada);
        } catch (AccesoDenegado e) {
            throw e;                                   // respuesta del repositorio: pasa tal cual
        } catch (ServicioNoDisponible e) {
            throw new ErrorAmi("repositorio no disponible");
        } catch (LocalException e) {
            throw new ErrorAmi("repositorio no disponible");
        }
    }

    private <R> R llamarSinReintento(Localizador.Llamada<RepositorioDatosRedPrx, R> llamada) throws ErrorAmi {
        try { return localizador.invocarSinReintento(llamada); }
        catch (LocalException | ServicioNoDisponible e) { throw new ErrorAmi("repositorio no disponible"); }
    }

    @Override
    public void guardarLecturas(String idCorrida, Lectura[] lote) throws ErrorAmi {
        llamarSinReintento(p -> {
            p.guardarLecturas(idCorrida, lote);
            return null;
        });
    }

    @Override
    public void guardarEventos(String idCorrida, EventoRed[] eventos) throws ErrorAmi {
        llamarSinReintento(p -> {
            p.guardarEventos(idCorrida, eventos);
            return null;
        });
    }

    @Override
    public String[] registrarEnBandeja(String idCorrida, SenalCritica[] recibidas) throws ErrorAmi {
        return llamar(p -> p.registrarEnBandeja(idCorrida, recibidas));
    }

    @Override
    public int guardarEventosCriticos(String idCorrida, EventoRed[] eventos, String[] idsMensaje) throws ErrorAmi {
        return llamarSinReintento(p -> p.guardarEventosCriticos(idCorrida, eventos, idsMensaje));
    }

    @Override
    public void marcarProcesadas(String[] idsMensaje) throws ErrorAmi {
        llamar(p -> {
            p.marcarProcesadas(idsMensaje);
            return null;
        });
    }

    @Override
    public SenalCritica[] pendientesBandeja(int maximo) throws ErrorAmi {
        return llamar(p -> p.pendientesBandeja(maximo));
    }

    @Override
    public void guardarEstados(EstadoTransformador[] estados) throws ErrorAmi {
        llamar(p -> {
            p.guardarEstados(estados);
            return null;
        });
    }

    @Override
    public EstadoTransformador[] obtenerEstados() throws ErrorAmi {
        return llamar(RepositorioDatosRedPrx::obtenerEstados);         // idempotent: reintenta
    }

    @Override
    public Topologia obtenerTopologia() throws ErrorAmi {
        return llamar(RepositorioDatosRedPrx::obtenerTopologia);
    }

    @Override
    public void cargarTopologia(Topologia t) {
        throw new UnsupportedOperationException("la topologia se carga en el servicio repositorio, no a distancia");
    }

    @Override
    public UsuarioRegistrado buscarUsuario(String usuario) throws ErrorAmi, AccesoDenegado {
        return llamar(p -> p.buscarUsuario(usuario));
    }

    @Override
    public void guardarResultado(ResultadoAnalitica r) throws ErrorAmi {
        guardarResultado(r, System.currentTimeMillis() - r.duracionMs);      // igual que RepositorioJdbc
    }

    @Override
    public void guardarResultado(ResultadoAnalitica r, long inicioMs) throws ErrorAmi {
        llamar(p -> {
            p.guardarResultado(r, inicioMs);
            return null;
        });
    }

    @Override
    public BalanceTransformador[] consultarBalance(String idCorrida, int mes) throws ErrorAmi {
        return llamar(p -> p.consultarBalance(idCorrida, mes));
    }

    @Override
    public void guardarReporte(ReporteCampo r) throws ErrorAmi {
        llamar(p -> {
            p.guardarReporte(r);
            return null;
        });
    }

    @Override
    public void cerrar() {
        // nada que cerrar: el communicator y el localizador son de quien creo este objeto
    }
}
