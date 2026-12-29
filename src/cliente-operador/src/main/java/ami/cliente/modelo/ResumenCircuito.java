package ami.cliente.modelo;

import SmartGrid.EstadoOperativo;
import java.util.Map;

// Conteo de transformadores por estado en un circuito (dato listo para pintar).
public record ResumenCircuito(String zona, String circuitId, Map<EstadoOperativo, Integer> porEstado) {
    public int total() {
        int t = 0;
        for (int n : porEstado.values()) {
            t += n;
        }
        return t;
    }
}
