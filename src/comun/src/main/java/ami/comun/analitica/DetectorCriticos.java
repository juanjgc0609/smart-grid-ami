package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Marca como CRITICO a un transformador con ALTO RIESGO durante K meses consecutivos
 * (K = mesesConsecutivosCritico, [PENDIENTE: confirmar con el equipo]).
 */
public final class DetectorCriticos {
    private final ConfigAnalitica config;

    public DetectorCriticos(ConfigAnalitica config) {
        this.config = config;
    }

    /** Ids de transformadores criticos, ordenados. */
    public List<String> transformadoresCriticos(List<BalanceTransformador> balances) {
        // transformador -> meses (ordenados) en los que esta en ALTO RIESGO
        Map<String, TreeSet<Integer>> mesesEnRiesgo = new TreeMap<>();
        for (BalanceTransformador b : balances) {
            if (ClasificadorPerdidas.esAltoRiesgo(b.clasificacion)) {
                mesesEnRiesgo.computeIfAbsent(b.transformerId, k -> new TreeSet<>()).add(b.mes);
            }
        }
        List<String> criticos = new ArrayList<>();
        for (Map.Entry<String, TreeSet<Integer>> e : mesesEnRiesgo.entrySet()) {
            int racha = 0;
            int anterior = Integer.MIN_VALUE;
            for (int mes : e.getValue()) {
                racha = (mes == anterior + 1) ? racha + 1 : 1;
                anterior = mes;
                if (racha >= config.mesesConsecutivosCritico) {
                    criticos.add(e.getKey());
                    break;
                }
            }
        }
        return criticos;
    }

    /**
     * Circuitos con al menos un transformador critico.
     * [PENDIENTE: confirmar con el equipo la definicion de circuito critico.]
     */
    public List<String> circuitosCriticos(List<BalanceTransformador> balances, List<String> transformadoresCriticos) {
        TreeSet<String> circuitos = new TreeSet<>();
        for (BalanceTransformador b : balances) {
            if (transformadoresCriticos.contains(b.transformerId)) {
                circuitos.add(b.circuitId);
            }
        }
        return new ArrayList<>(circuitos);
    }
}
