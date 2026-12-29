package ami.comun.persistencia;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.RepositorioDatosRed;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.SenalCritica;
import SmartGrid.Topologia;
import SmartGrid.UsuarioRegistrado;
import com.zeroc.Ice.Current;
import java.util.concurrent.atomic.AtomicLong;

/**
 * C3 como servicio ICE (distribuida): el servant del repositorio. No tiene logica propia: cada operacion del
 * contrato Slice delega en un RepositorioDatos (RepositorioJdbc en 205m05, RepositorioMemoria en pruebas).
 * Una excepcion inesperada se convierte en ErrorAmi para que el cliente no vea una UnknownException opaca.
 * Cuenta llamadas, errores y lo guardado (metricas del servicio repositorio). No cierra el repositorio:
 * quien lo creo lo cierra.
 */
public class RepositorioDatosRedI implements RepositorioDatosRed {

    @FunctionalInterface
    private interface Operacion<T> {
        T ejecutar() throws ErrorAmi;
    }

    private final RepositorioDatos repositorio;
    private final AtomicLong llamadas = new AtomicLong();
    private final AtomicLong errores = new AtomicLong();
    private final AtomicLong lecturasGuardadas = new AtomicLong();
    private final AtomicLong eventosGuardados = new AtomicLong();
    private final AtomicLong criticosInsertados = new AtomicLong();

    public RepositorioDatosRedI(RepositorioDatos repositorio) {
        this.repositorio = repositorio;
    }

    private <T> T ejecutar(Operacion<T> operacion) throws ErrorAmi {
        llamadas.incrementAndGet();
        try {
            return operacion.ejecutar();
        } catch (AccesoDenegado e) {
            throw e;                                  // respuesta normal del servicio, no es un error del repositorio
        } catch (ErrorAmi e) {
            errores.incrementAndGet();
            System.err.println("[repositorio] operacion fallida: " + e.razon + "; causa=" + e.getCause());
            if (e.getCause() == null) {
                throw new ErrorAmi(e.razon);          // validacion propia (sin causa JDBC): el cliente ve el motivo
            }
            throw new ErrorAmi("error del repositorio");   // JDBC/SQL: detalle solo en el log
        } catch (IllegalArgumentException e) {
            errores.incrementAndGet();
            System.err.println("[repositorio] argumento invalido: " + e);
            throw new ErrorAmi(e.getMessage() == null ? "argumento invalido" : e.getMessage());
        } catch (RuntimeException e) {
            errores.incrementAndGet();
            System.err.println("[repositorio] fallo inesperado: " + e);
            throw new ErrorAmi("error interno del repositorio");
        }
    }

    @Override
    public void guardarLecturas(String idCorrida, Lectura[] lote, Current current) throws ErrorAmi {
        ejecutar(() -> {
            repositorio.guardarLecturas(idCorrida, lote);
            lecturasGuardadas.addAndGet(lote.length);
            return null;
        });
    }

    @Override
    public void guardarEventos(String idCorrida, EventoRed[] eventos, Current current) throws ErrorAmi {
        ejecutar(() -> {
            repositorio.guardarEventos(idCorrida, eventos);
            eventosGuardados.addAndGet(eventos.length);
            return null;
        });
    }

    @Override
    public String[] registrarEnBandeja(String idCorrida, SenalCritica[] s, Current current) throws ErrorAmi {
        return ejecutar(() -> repositorio.registrarEnBandeja(idCorrida, s));
    }

    @Override
    public void marcarProcesadas(String[] idsMensaje, Current current) throws ErrorAmi {
        ejecutar(() -> {
            repositorio.marcarProcesadas(idsMensaje);
            return null;
        });
    }

    @Override
    public int guardarEventosCriticos(String idCorrida, EventoRed[] eventos, String[] idsMensaje, Current current)
            throws ErrorAmi {
        int insertados = ejecutar(() -> repositorio.guardarEventosCriticos(idCorrida, eventos, idsMensaje));
        criticosInsertados.addAndGet(insertados);
        return insertados;
    }

    @Override
    public SenalCritica[] pendientesBandeja(int maximo, Current current) throws ErrorAmi {
        return ejecutar(() -> repositorio.pendientesBandeja(maximo));
    }

    @Override
    public void guardarEstados(EstadoTransformador[] estados, Current current) throws ErrorAmi {
        ejecutar(() -> {
            repositorio.guardarEstados(estados);
            return null;
        });
    }

    @Override
    public EstadoTransformador[] obtenerEstados(Current current) throws ErrorAmi {
        return ejecutar(repositorio::obtenerEstados);
    }

    @Override
    public Topologia obtenerTopologia(Current current) throws ErrorAmi {
        return ejecutar(repositorio::obtenerTopologia);
    }

    @Override
    public UsuarioRegistrado buscarUsuario(String usuario, Current current) throws AccesoDenegado, ErrorAmi {
        return ejecutar(() -> repositorio.buscarUsuario(usuario));
    }

    @Override
    public void guardarResultado(ResultadoAnalitica r, long inicioMs, Current current) throws ErrorAmi {
        ejecutar(() -> {
            repositorio.guardarResultado(r, inicioMs);
            return null;
        });
    }

    @Override
    public BalanceTransformador[] consultarBalance(String idCorrida, int mes, Current current) throws ErrorAmi {
        return ejecutar(() -> repositorio.consultarBalance(idCorrida, mes));
    }

    @Override
    public void guardarReporte(ReporteCampo r, Current current) throws ErrorAmi {
        ejecutar(() -> {
            repositorio.guardarReporte(r);
            return null;
        });
    }

    // ---- metricas del servicio (acumuladas)

    public long llamadas() {
        return llamadas.get();
    }

    public long errores() {
        return errores.get();
    }

    public long lecturasGuardadas() {
        return lecturasGuardadas.get();
    }

    public long eventosGuardados() {
        return eventosGuardados.get();
    }

    public long criticosInsertados() {
        return criticosInsertados.get();
    }
}
