package ami.comun.estado;

import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstadoPrx;

/**
 * Estrategia de entrega de una notificacion al observador (abierto/cerrado: TableroEstado no cambia
 * si cambia la forma de entregar). Implementaciones: EntregadorSincrono (monolito) y, mas adelante,
 * una asincrona (distribuida).
 */
public interface Entregador {

    /**
     * Entrega los cambios al observador. Si la entrega falla (observador caido, timeout) llama a alFallar,
     * que retira al observador del tablero. Puede hacerlo en otro hilo si la entrega es asincrona.
     */
    void entregar(ObservadorEstadoPrx observador, EstadoTransformador[] cambios, Runnable alFallar);
}
