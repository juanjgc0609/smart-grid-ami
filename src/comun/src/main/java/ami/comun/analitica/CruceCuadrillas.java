package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import SmartGrid.ReporteCampo;
import ami.comun.csv.NormalizadorIds;
import ami.comun.util.Tiempo;
import ami.comun.dominio.MapaTopologia;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Cruza los reportes de las cuadrillas con los balances: cuenta reportes por transformador y mes. */
public final class CruceCuadrillas {
    private CruceCuadrillas() { }

    /** Transformador del reporte: por transformerId, o por el id del medidor/macromedidor. Null si no se resuelve. */
    public static String resolverTransformador(ReporteCampo r, MapaTopologia mapa) {
        String t = NormalizadorIds.transformador(r.transformerId);
        if (t != null && mapa.existeTransformador(t)) {
            return t;
        }
        String dispositivo = NormalizadorIds.macro(r.meterId);     // MACRO-T101 -> MACRO-T-101
        return dispositivo == null ? null : mapa.transformadorDeDispositivo(dispositivo);
    }

    /** Rellena eventosCampo de cada balance. Devuelve cuantos reportes no se pudieron asignar a un transformador. */
    public static int asignar(List<BalanceTransformador> balances, List<ReporteCampo> reportes, MapaTopologia mapa) {
        Map<String, Integer> cuenta = new HashMap<>();      // "T-101|1" -> reportes
        int sinResolver = 0;
        for (ReporteCampo r : reportes) {
            String t = resolverTransformador(r, mapa);
            if (t == null) {
                sinResolver++;
                continue;
            }
            cuenta.merge(t + "|" + Tiempo.mes(r.fechaHora), 1, Integer::sum);
        }
        for (BalanceTransformador b : balances) {
            b.eventosCampo = cuenta.getOrDefault(b.transformerId + "|" + b.mes, 0);
        }
        return sinResolver;
    }
}
