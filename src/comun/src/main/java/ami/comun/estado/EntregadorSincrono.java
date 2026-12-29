package ami.comun.estado;

import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstadoPrx;
import com.zeroc.Ice.LocalException;

/**
 * Entrega sincrona (monolito): la llamada ICE se hace directamente en el hilo que publica y espera la
 * respuesta. Un observador lento retrasa el procesamiento: es parte de lo que mide la linea base.
 * El timeout de invocacion evita esperar para siempre a un cliente caido.
 */
public class EntregadorSincrono implements Entregador {

    private final int timeoutMs;

    public EntregadorSincrono(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    @Override
    public void entregar(ObservadorEstadoPrx observador, EstadoTransformador[] cambios, Runnable alFallar) {
        try {
            observador.ice_invocationTimeout(timeoutMs).estadoCambiado(cambios);
        } catch (LocalException e) {
            alFallar.run();
        }
    }
}
