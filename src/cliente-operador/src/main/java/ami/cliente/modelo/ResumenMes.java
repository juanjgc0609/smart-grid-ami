package ami.cliente.modelo;

import SmartGrid.BalanceCircuito;
import SmartGrid.ResultadoAnalitica;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

// Una fila de la tabla "por mes" del balance: suma de todos los circuitos de ese mes.
public record ResumenMes(int mes, double inyectadaKwh, double medidoresKwh, double perdidasKwh,
                         double porcentajePerdidas, int transformadoresCriticos) {

    public static List<ResumenMes> desde(ResultadoAnalitica r) {
        TreeMap<Integer, double[]> acumulado = new TreeMap<>();   // mes -> {inyectada, medidores, perdidas, criticos}
        if (r.porCircuito != null) {
            for (BalanceCircuito c : r.porCircuito) {
                double[] a = acumulado.computeIfAbsent(c.mes, m -> new double[4]);
                a[0] += c.energiaInyectadaKwh;
                a[1] += c.energiaMedidoresKwh;
                a[2] += c.perdidasKwh;
                a[3] += c.transformadoresCriticos;
            }
        }
        List<ResumenMes> filas = new ArrayList<>();
        acumulado.forEach((mes, a) -> {
            double pct = a[0] > 0 ? a[2] / a[0] * 100.0 : 0.0;
            filas.add(new ResumenMes(mes, a[0], a[1], a[2], pct, (int) a[3]));
        });
        return filas;
    }
}
