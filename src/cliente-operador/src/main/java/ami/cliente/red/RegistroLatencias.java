package ami.cliente.red;

import SmartGrid.EstadoTransformador;
import java.util.ArrayList;
import java.util.List;

// Mide la latencia de notificacion: ahora (en el cliente) menos tsEmisionOrigen (marca puesta por el simulador).
// Si simulador y cliente estan en maquinas distintas, la medida incluye el desfase de relojes.
// Compartido entre hilos de ICE: todo synchronized. Guarda como maximo "maximo" medidas.
public class RegistroLatencias {

    public record Medida(String operador, String zona, String transformerId, String estado,
                         long tsEmisionOrigen, long tsRecibido) {
        public long latenciaMs() {
            return tsRecibido - tsEmisionOrigen;
        }
    }

    private final List<Medida> medidas = new ArrayList<>();
    private final int maximo;
    private long descartadas = 0;

    public RegistroLatencias(int maximo) {
        this.maximo = maximo;
    }

    public synchronized void registrar(String operador, EstadoTransformador c, long tsRecibido) {
        if (medidas.size() >= maximo) {
            descartadas++;
            return;
        }
        medidas.add(new Medida(operador, c.zona, c.transformerId, c.estado.name(), c.tsEmisionOrigen, tsRecibido));
    }

    public synchronized List<Medida> copia() {
        return new ArrayList<>(medidas);
    }

    public synchronized int cantidad() {
        return medidas.size();
    }

    public synchronized long descartadas() {
        return descartadas;
    }

    // Percentil por rango mas cercano sobre una lista ya ordenada (p entre 0 y 100).
    public static long percentil(List<Long> ordenada, double p) {
        if (ordenada.isEmpty()) {
            return 0;
        }
        int idx = (int) Math.ceil(p / 100.0 * ordenada.size()) - 1;
        return ordenada.get(Math.max(0, Math.min(idx, ordenada.size() - 1)));
    }
}
