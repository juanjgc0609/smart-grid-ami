package ami.simulador.campo;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Eventos operativos que la cuadrilla puede reportar desde la terminal portatil (R1.3), parametrizados con su
 * categoria y su prioridad de atencion. La terminal los ofrece como un menu numerado (R2: se recorre con los botones
 * de avance y retroceso y se confirma con el pulsador central; en el simulador se escribe el numero).
 * Las descripciones siguen la especificacion y el formato de eventos_cuadrillas.csv ("fusible primario fundido", "Alta").
 */
public final class CatalogoReportesCampo {
    public record Tipo(int numero, String descripcion, String categoria, String prioridad) { }

    public static final List<Tipo> TIPOS = List.of(
            new Tipo(1, "fusible primario fundido", "Falla de equipo", "Alta"),
            new Tipo(2, "aceite dielectrico degradado", "Mantenimiento", "Media"),
            new Tipo(3, "acometida adulterada", "Sospecha de fraude", "Alta"),
            new Tipo(4, "transformador sobrecargado", "Sobrecarga", "Alta"));

    private CatalogoReportesCampo() { }

    /** Busca el tipo por su numero de menu; lanza IllegalArgumentException si no existe. */
    public static Tipo porNumero(String numero) {
        for (Tipo t : TIPOS) if (String.valueOf(t.numero()).equals(numero)) return t;
        throw new IllegalArgumentException("Evento de campo inexistente: " + numero + ". Menu: " + menu());
    }

    public static String menu() {
        return TIPOS.stream().map(t -> t.numero() + " " + t.descripcion() + " (" + t.prioridad() + ")")
                .collect(Collectors.joining(" | "));
    }
}
