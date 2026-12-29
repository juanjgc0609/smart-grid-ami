package ami.monolito;

import SmartGrid.ErrorAmi;
import SmartGrid.GestorReportesCampo;
import SmartGrid.ReporteCampo;
import ami.comun.eventos.AlarmaReporteCampo;
import ami.comun.persistencia.RepositorioDatos;
import com.zeroc.Ice.Current;

/**
 * Servant de GestorReportesCampo (C7): guarda el reporte de cuadrilla en el repositorio y, si hay ingesta, lo
 * convierte en alarma (R4.2) que actualiza el estado de la red y notifica al operador por el Observer.
 */
public class ReportesMonolito implements GestorReportesCampo {

    private final RepositorioDatos repositorio;
    private final IngestaMonolito estado;           // null: solo persiste

    public ReportesMonolito(RepositorioDatos repositorio) {
        this(repositorio, null);
    }

    public ReportesMonolito(RepositorioDatos repositorio, IngestaMonolito estado) {
        this.repositorio = repositorio;
        this.estado = estado;
    }

    @Override
    public void registrarReporte(ReporteCampo r, Current current) throws ErrorAmi {
        if (r == null || r.idReporte == null || r.idReporte.isBlank()) {
            throw new ErrorAmi("reporte sin idReporte");
        }
        repositorio.guardarReporte(r);          // upsert por idReporte: repetirlo no duplica
        if (estado != null) {                   // repetirlo tampoco vuelve a notificar: el estado ya subio
            estado.aplicarReporte(AlarmaReporteCampo.evento(r), AlarmaReporteCampo.categoria(r.tipoEvento));
        }
    }
}
