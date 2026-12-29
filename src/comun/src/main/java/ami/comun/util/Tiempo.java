package ami.comun.util;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Conversiones de fecha. Todo el proyecto trabaja en UTC (epoch en milisegundos). */
public final class Tiempo {
    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private Tiempo() { }

    /** Dias desde 1970-01-01 para una fecha del calendario (algoritmo "days from civil", sin objetos). */
    public static long diasDesdeEpoch(int anio, int mes, int dia) {
        long y = mes <= 2 ? anio - 1 : anio;
        long era = Math.floorDiv(y, 400);
        long yoe = y - era * 400;
        long mp = (mes + 9) % 12;                 // marzo = 0
        long doy = (153 * mp + 2) / 5 + dia - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    public static long epochMs(int anio, int mes, int dia, int hora, int min, int seg) {
        return ((diasDesdeEpoch(anio, mes, dia) * 24 + hora) * 60 + min) * 60_000L + seg * 1000L;
    }

    /** Convierte "yyyy-MM-dd HH:mm:ss" (interpretado como UTC) a epoch ms. */
    public static long epochMs(String texto) {
        try {
            return LocalDateTime.parse(texto.trim(), FORMATO).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Fecha invalida (se esperaba yyyy-MM-dd HH:mm:ss): '" + texto + "'", e);
        }
    }

    public static String formato(long epochMs) {
        return LocalDateTime.ofEpochSecond(Math.floorDiv(epochMs, 1000), 0, ZoneOffset.UTC).format(FORMATO);
    }

    /** Mes (1 a 12) de un instante UTC. */
    public static int mes(long epochMs) {
        return LocalDateTime.ofEpochSecond(Math.floorDiv(epochMs, 1000), 0, ZoneOffset.UTC).getMonthValue();
    }
}
