package ami.comun.eventos;

import SmartGrid.Lectura;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * C2 ExtractorCampos: valida una lectura antes de procesarla.
 * Reglas: ids no vacios, codigo de evento no vacio, timestamp de medicion positivo, voltaje y energia
 * acumulada numeros finitos y no negativos, y potencia un numero finito (puede ser negativa: una inyeccion
 * a la red, p. ej. generacion distribuida, no es un error).
 * Cuenta los rechazos por motivo (rechazosPorMotivo): el contador es seguro entre hilos, asi que el
 * extractor se puede compartir.
 */
public class ExtractorCampos {

    /** Resultado de validar: valida o invalida con el motivo. */
    public static final class Resultado {
        public final boolean valida;
        public final String motivo; // vacio si es valida

        private Resultado(boolean valida, String motivo) {
            this.valida = valida;
            this.motivo = motivo;
        }

        static Resultado ok() {
            return new Resultado(true, "");
        }

        static Resultado invalida(String motivo) {
            return new Resultado(false, motivo);
        }
    }

    private final Map<String, LongAdder> rechazos = new ConcurrentHashMap<>();

    /** Copia de los contadores de rechazo: motivo -> cuantas lecturas se rechazaron por ese motivo. */
    public Map<String, Long> rechazosPorMotivo() {
        Map<String, Long> copia = new TreeMap<>();
        rechazos.forEach((motivo, n) -> copia.put(motivo, n.sum()));
        return copia;
    }

    public Resultado validar(Lectura l) {
        Resultado r = revisar(l);
        if (!r.valida) {
            rechazos.computeIfAbsent(r.motivo, k -> new LongAdder()).increment();
        }
        return r;
    }

    private Resultado revisar(Lectura l) {
        if (l == null) {
            return Resultado.invalida("lectura nula");
        }
        if (vacio(l.meterId)) {
            return Resultado.invalida("meterId vacio");
        }
        if (vacio(l.transformerId)) {
            return Resultado.invalida("transformerId vacio");
        }
        if (vacio(l.codigoEvento)) {
            return Resultado.invalida("codigoEvento vacio");
        }
        if (l.tsMedicion <= 0) {
            return Resultado.invalida("tsMedicion debe ser mayor que 0");
        }
        String malo = campoNumericoInvalido(l);
        if (malo != null) {
            return Resultado.invalida(malo);
        }
        return Resultado.ok();
    }

    /** Motivo del primer campo numerico malo, o null si todos estan bien. */
    private static String campoNumericoInvalido(Lectura l) {
        if (!bueno(l.voltajeRms)) {
            return "voltajeRms no es un numero finito no negativo";
        }
        if (!Double.isFinite(l.potenciaActivaKw)) {
            return "potenciaActivaKw no es un numero finito";
        }
        if (!bueno(l.energiaAcumuladaKwh)) {
            return "energiaAcumuladaKwh no es un numero finito no negativo";
        }
        return null;
    }

    private static boolean bueno(double v) {
        return Double.isFinite(v) && v >= 0;
    }

    private static boolean vacio(String s) {
        return s == null || s.isBlank();
    }
}
