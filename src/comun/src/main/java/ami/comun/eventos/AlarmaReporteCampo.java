package ami.comun.eventos;

import SmartGrid.EventoRed;
import SmartGrid.ReporteCampo;
import ami.comun.eventos.CodigosEvento.Categoria;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Reporte de cuadrilla como alarma (R1.3 -> R4.2): C7 GestorReportesCampo traduce el reporte a un evento de red y lo
 * pasa por ReglasEstado, asi la alarma le llega al operador por el mismo Observer que las senales de los medidores.
 * La categoria sale del tipo de evento reportado (texto libre de la cuadrilla, como en eventos_cuadrillas.csv):
 *   fusible fundido / corte / sin servicio      -> CORTE        (SinServicio)
 *   acometida adulterada / fraude / manipulacion -> FRAUDE       (Critico)
 *   transformador sobrecargado                   -> SOBRECARGA   (Alerta)
 *   caida de tension / voltaje                   -> CAIDA_TENSION (Alerta)
 *   cualquier otro (p. ej. aceite degradado)     -> DESCONOCIDO  (Alerta: un reporte nunca se descarta)
 * El evento usa fechaHora como tsMedicion: es la hora del hecho en el tiempo de la red (el simulador la toma del reloj
 * simulado), la misma base de tiempo de las lecturas, para que la ventana de normalizacion sea coherente.
 */
public final class AlarmaReporteCampo {
    /** Prefijo de ultimoEvento: el operador distingue un reporte de campo de un codigo de medidor. */
    public static final String PREFIJO = "CAMPO:";

    private AlarmaReporteCampo() { }

    public static Categoria categoria(String tipoEvento) {
        String t = normalizar(tipoEvento);
        if (t.contains("fusible") || t.contains("corte") || t.contains("sin servicio") || t.contains("apagon")) return Categoria.CORTE;
        if (t.contains("adulter") || t.contains("fraude") || t.contains("manipul") || t.contains("ilegal")) return Categoria.FRAUDE;
        if (t.contains("sobrecarg")) return Categoria.SOBRECARGA;
        if (t.contains("tension") || t.contains("voltaje")) return Categoria.CAIDA_TENSION;
        return Categoria.DESCONOCIDO;
    }

    public static EventoRed evento(ReporteCampo r) {
        Categoria c = categoria(r.tipoEvento);
        String tipo = r.tipoEvento == null ? "" : r.tipoEvento.trim();
        return new EventoRed(nvl(r.meterId), nvl(r.transformerId), r.fechaHora, PREFIJO + tipo, c.name(), c.prioridad,
                r.idReporte, r.tsEmision);
    }

    private static String normalizar(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
