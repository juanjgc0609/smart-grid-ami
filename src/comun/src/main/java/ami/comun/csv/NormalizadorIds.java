package ami.comun.csv;

import java.util.regex.Pattern;

/** Corrige ids mal formados que trae el dataset (p. ej. MACRO-T101 en lugar de MACRO-T-101). */
public final class NormalizadorIds {
    private static final Pattern MACRO_SIN_GUION = Pattern.compile("^MACRO-T(\\d+)$");
    private static final Pattern TRANSFORMADOR_SIN_GUION = Pattern.compile("^T(\\d+)$");

    private NormalizadorIds() { }

    /** MACRO-T101 pasa a MACRO-T-101; los ids bien formados y los SM-xxxx quedan igual. */
    public static String macro(String id) {
        if (id == null) {
            return null;
        }
        String limpio = id.trim();
        return MACRO_SIN_GUION.matcher(limpio).replaceFirst("MACRO-T-$1");
    }

    /** T101 pasa a T-101 (por si algun archivo trae el transformador sin guion). */
    public static String transformador(String id) {
        if (id == null) {
            return null;
        }
        String limpio = id.trim();
        return TRANSFORMADOR_SIN_GUION.matcher(limpio).replaceFirst("T-$1");
    }
}
