package ami.cliente.red;

import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstado;
import ami.cliente.modelo.ModeloRed;
import com.zeroc.Ice.Current;

// Observer (lado suscriptor): servant del callback que el servicio de estado invoca.
// Solo registra la latencia y pasa los cambios al modelo; no hace nada lento (bloquearia el hilo de ICE).
public class ObservadorEstadoI implements ObservadorEstado {

    private final String operador;
    private final ModeloRed modelo;
    private final RegistroLatencias latencias;

    public ObservadorEstadoI(String operador, ModeloRed modelo, RegistroLatencias latencias) {
        this.operador = operador;
        this.modelo = modelo;
        this.latencias = latencias;
    }

    @Override
    public void estadoCambiado(EstadoTransformador[] cambios, Current current) {
        long ahora = System.currentTimeMillis();
        for (EstadoTransformador c : cambios) {
            if (c.tsEmisionOrigen > 0) {
                latencias.registrar(operador, c, ahora);
            }
        }
        modelo.aplicarCambios(cambios);
    }
}
