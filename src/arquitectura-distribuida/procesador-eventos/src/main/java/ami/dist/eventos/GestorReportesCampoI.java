package ami.dist.eventos;
import SmartGrid.*;
import ami.comun.eventos.AlarmaReporteCampo;
import ami.comun.eventos.ReglasEstado;
import ami.comun.persistencia.RepositorioDatos;
import com.zeroc.Ice.Current;

/**
 * C7: guarda el reporte de cuadrilla y lo convierte en alarma (R4.2). El cambio de estado sale por el mismo
 * PublicadorCambios que los datagramas (C9 PublicadorEstado -> observadores del operador).
 */
public final class GestorReportesCampoI implements GestorReportesCampo {
    private final RepositorioDatos repositorio;
    private final ReglasEstado reglas;              // null: solo persiste
    private final PublicadorCambios publicador;
    public GestorReportesCampoI(RepositorioDatos repositorio) { this(repositorio,null,null); }
    GestorReportesCampoI(RepositorioDatos repositorio,ReglasEstado reglas,PublicadorCambios publicador) {
        this.repositorio=repositorio;this.reglas=reglas;this.publicador=publicador;
    }
    @Override public void registrarReporte(ReporteCampo r,Current c) throws ErrorAmi {
        if(r==null || r.idReporte==null || r.idReporte.isBlank()) throw new ErrorAmi("reporte sin idReporte");
        repositorio.guardarReporte(r);
        if(reglas!=null) {   // idempotente: repetir el reporte no vuelve a cambiar el estado
            var cambios=reglas.aplicarReporte(AlarmaReporteCampo.evento(r),AlarmaReporteCampo.categoria(r.tipoEvento));
            publicador.agregar(cambios.toArray(EstadoTransformador[]::new));
        }
    }
}
