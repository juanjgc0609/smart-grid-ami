package ami.cliente.modelo;

import SmartGrid.EstadoTransformador;

// Observer LOCAL (dentro del cliente): el modelo avisa a quien este interesado (la vista) cuando cambia.
// Ojo: se invoca desde el hilo de ICE que recibio el callback; las implementaciones deben ser rapidas.
public interface OyenteModelo {
    // Se aplico una foto completa (suscripcion o "refrescar").
    void fotoAplicada(int transformadores);

    // Un transformador paso a un estado critico (Critico o SinServicio) distinto del que tenia.
    void alertaNueva(EstadoTransformador alerta);
}
