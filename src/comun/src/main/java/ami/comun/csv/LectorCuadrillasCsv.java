package ami.comun.csv;

import SmartGrid.ReporteCampo;
import ami.comun.util.Tiempo;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Lee eventos_cuadrillas.csv. La fecha pasa a epoch ms UTC; tsEmision queda en 0 (lo pone quien emite). */
public final class LectorCuadrillasCsv {
    private LectorCuadrillasCsv() { }

    public static List<ReporteCampo> leer(Path archivo) {
        // id_reporte,fecha_hora,tecnico_id,transformer_id,meter_id,tipo_evento,prioridad,estado_atencion
        List<ReporteCampo> lista = new ArrayList<>();
        for (Csv.Fila f : Csv.leer(archivo, 8)) {
            ReporteCampo r = new ReporteCampo();
            r.idReporte = f.texto(0);
            try {
                r.fechaHora = Tiempo.epochMs(f.texto(1));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(archivo + ", linea " + f.linea + ": " + e.getMessage(), e);
            }
            r.tecnicoId = f.texto(2);
            r.transformerId = NormalizadorIds.transformador(f.texto(3));
            r.meterId = NormalizadorIds.macro(f.texto(4));     // aqui se corrige MACRO-T101
            r.tipoEvento = f.texto(5);
            r.prioridad = f.texto(6);
            r.estadoAtencion = f.texto(7);
            r.tsEmision = 0L;
            lista.add(r);
        }
        return lista;
    }
}
