package ami.comun.persistencia;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.SenalCritica;
import SmartGrid.Topologia;
import SmartGrid.UsuarioRegistrado;
import java.util.Map;

/**
 * C3 Repositorio de datos: lo que el monolito y los servicios necesitan guardar y leer.
 * Dos implementaciones: RepositorioJdbc (PostgreSQL) y RepositorioMemoria (pruebas y demos sin base).
 * Quien la usa depende de esta interfaz, no de la implementacion (se elige por configuracion).
 */
public interface RepositorioDatos {

    void guardarLecturas(String idCorrida, Lectura[] lote) throws ErrorAmi;

    void guardarEventos(String idCorrida, EventoRed[] eventos) throws ErrorAmi;

    /** Reliable Messaging, destino: devuelve los idMensaje que quedan PENDIENTES (nuevos o aun sin procesar). */
    String[] registrarEnBandeja(String idCorrida, SenalCritica[] recibidas) throws ErrorAmi;

    /** Marca procesados los mensajes e inserta solo los eventos de los que seguian PENDIENTES. Devuelve los insertados. */
    int guardarEventosCriticos(String idCorrida, EventoRed[] eventos, String[] idsMensaje) throws ErrorAmi;

    void marcarProcesadas(String[] idsMensaje) throws ErrorAmi;

    SenalCritica[] pendientesBandeja(int maximo) throws ErrorAmi;

    void guardarEstados(EstadoTransformador[] estados) throws ErrorAmi;

    /** Ultimo estado guardado de cada transformador (vacio si nunca se guardo nada). */
    EstadoTransformador[] obtenerEstados() throws ErrorAmi;

    Topologia obtenerTopologia() throws ErrorAmi;

    void cargarTopologia(Topologia t) throws ErrorAmi;

    UsuarioRegistrado buscarUsuario(String usuario) throws ErrorAmi, AccesoDenegado;

    void guardarResultado(ResultadoAnalitica r) throws ErrorAmi;

    /** Igual, con el instante real de inicio de la corrida (epoch ms) que conoce quien la midio. */
    void guardarResultado(ResultadoAnalitica r, long inicioMs) throws ErrorAmi;

    /** mes menor o igual a 0 significa todos los meses. */
    BalanceTransformador[] consultarBalance(String idCorrida, int mes) throws ErrorAmi;

    void guardarReporte(ReporteCampo r) throws ErrorAmi;

    /**
     * R14: cuenta los eventos de un codigo (p. ej. LAST_GASP) por transformador y mes, entre mesDesde y mesHasta.
     * La clave es "transformerId|mes". No cuenta dos veces el mismo medidor en el mismo instante
     * (el Reliable Messaging puede dejar duplicados). Solo lo usan las implementaciones que sirven la consulta externa.
     */
    default Map<String, Integer> contarEventos(String codigo, int mesDesde, int mesHasta) throws ErrorAmi {
        throw new UnsupportedOperationException("contarEventos no esta disponible en esta implementacion");
    }

    /** R14: id de la corrida de analitica mas reciente, o null si no hay ninguna. */
    default String ultimaCorrida() throws ErrorAmi {
        throw new UnsupportedOperationException("ultimaCorrida no esta disponible en esta implementacion");
    }

    /** Libera recursos (conexiones). */
    void cerrar();
}
