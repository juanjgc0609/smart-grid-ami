package ami.comun.csv;

import SmartGrid.BalanceTransformador;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Lee balance_mensual_referencia.csv (los valores de referencia del dataset). */
public final class LectorReferenciaCsv {
    private LectorReferenciaCsv() { }

    public static List<BalanceTransformador> leer(Path archivo) {
        // mes,nombre_mes,circuit_id,transformer_id,energia_inyectada_kwh,
        // energia_registrada_medidores_kwh,perdidas_totales_kwh,porcentaje_perdidas,clasificacion_analitica
        List<BalanceTransformador> lista = new ArrayList<>();
        for (Csv.Fila f : Csv.leer(archivo, 9)) {
            BalanceTransformador b = new BalanceTransformador();
            b.mes = f.entero(0);
            b.circuitId = f.texto(2);
            b.transformerId = f.texto(3);
            b.energiaInyectadaKwh = f.decimal(4);
            b.energiaMedidoresKwh = f.decimal(5);
            b.perdidasKwh = f.decimal(6);
            b.porcentajePerdidas = f.decimal(7);
            b.clasificacion = f.texto(8);
            lista.add(b);
        }
        return lista;
    }
}
