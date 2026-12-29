package ami.comun.eventos;

import SmartGrid.EventoRed;
import ami.comun.eventos.CodigosEvento.Categoria;

/**
 * C5 PriorizadorEventos: asigna la prioridad (1 = la mas alta) y dice si un evento es critico.
 *   1: corte (Last Gasp) y fraude      2: sobrecarga      3: caida de tension y desconocidos
 *   4: normal (no es un evento)
 * Critico = corte o fraude: decide el carril de prioridad alta y el envio confiable.
 */
public class PriorizadorEventos {

    private final CodigosEvento codigos;

    public PriorizadorEventos(CodigosEvento codigos) {
        this.codigos = codigos;
    }

    public int prioridad(Categoria c) {
        return c.prioridad;                      // la tabla vive en CodigosEvento.Categoria
    }

    public int prioridad(String codigo) {
        return prioridad(codigos.categoriaDe(codigo));
    }

    public boolean esCritico(String codigo) {
        return codigos.categoriaDe(codigo).esCritico;
    }

    /** Devuelve una copia del evento con la prioridad asignada. */
    public EventoRed asignar(EventoRed e) {
        return new EventoRed(e.meterId, e.transformerId, e.tsMedicion, e.codigoEvento, e.categoria,
                prioridad(e.codigoEvento), e.idMensaje, e.tsEmision);
    }
}
