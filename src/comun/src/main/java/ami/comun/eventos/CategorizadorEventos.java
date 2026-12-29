package ami.comun.eventos;

import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento.Categoria;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * C4 CategorizadorEventos: convierte una lectura en un evento de red con su categoria.
 * Una lectura NORMAL no es un evento (devuelve Optional vacio). Un codigo desconocido si lo es.
 * El evento sale con prioridad 0 e idMensaje vacio; PriorizadorEventos pone la prioridad.
 */
public class CategorizadorEventos {

    private final CodigosEvento codigos;

    public CategorizadorEventos(CodigosEvento codigos) {
        this.codigos = codigos;
    }

    public Optional<EventoRed> categorizar(Lectura l) {
        return categorizar(l, "");
    }

    /** Igual que categorizar(l) pero con el idMensaje del envio confiable (para los criticos). */
    public Optional<EventoRed> categorizar(Lectura l, String idMensaje) {
        Categoria c = codigos.categoriaDe(l.codigoEvento);
        if (c == Categoria.NORMAL) {
            return Optional.empty();
        }
        return Optional.of(new EventoRed(l.meterId, l.transformerId, l.tsMedicion, l.codigoEvento,
                c.name(), 0, idMensaje == null ? "" : idMensaje, l.tsEmision));
    }

    /** Categoriza un lote y descarta las lecturas normales. */
    public List<EventoRed> categorizarLote(Lectura[] lote) {
        List<EventoRed> eventos = new ArrayList<>();
        for (Lectura l : lote) {
            categorizar(l).ifPresent(eventos::add);
        }
        return eventos;
    }
}
