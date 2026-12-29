package ami.comun.analitica;

import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Suma los balances de los transformadores por circuito y mes (salida ordenada por circuito y mes). */
public final class ConsolidadorCircuitos {
    private ConsolidadorCircuitos() { }

    public static List<BalanceCircuito> consolidar(List<BalanceTransformador> balances) {
        // clave "circuito|mes" con el mes en 2 digitos para que el orden de texto sea el correcto
        Map<String, BalanceCircuito> porClave = new TreeMap<>();
        for (BalanceTransformador b : balances) {
            String clave = b.circuitId + "|" + String.format("%02d", b.mes);
            BalanceCircuito c = porClave.get(clave);
            if (c == null) {
                c = new BalanceCircuito();
                c.circuitId = b.circuitId;
                c.mes = b.mes;
                porClave.put(clave, c);
            }
            c.energiaInyectadaKwh += b.energiaInyectadaKwh;
            c.energiaMedidoresKwh += b.energiaMedidoresKwh;
            if (ClasificadorPerdidas.esAltoRiesgo(b.clasificacion)) {
                c.transformadoresCriticos++;
            }
        }
        List<BalanceCircuito> lista = new ArrayList<>(porClave.values());
        for (BalanceCircuito c : lista) {
            // se redondea a 2 decimales al final, igual que el balance por transformador
            c.energiaInyectadaKwh = CalculadorBalance.redondear2(c.energiaInyectadaKwh);
            c.energiaMedidoresKwh = CalculadorBalance.redondear2(c.energiaMedidoresKwh);
            c.perdidasKwh = CalculadorBalance.redondear2(c.energiaInyectadaKwh - c.energiaMedidoresKwh);
            c.porcentajePerdidas = c.energiaInyectadaKwh > 0
                    ? CalculadorBalance.redondear2(c.perdidasKwh / c.energiaInyectadaKwh * 100.0) : 0.0;
        }
        return lista;
    }
}
