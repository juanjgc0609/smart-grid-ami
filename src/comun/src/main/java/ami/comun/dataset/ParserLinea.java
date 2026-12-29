package ami.comun.dataset;

import SmartGrid.Lectura;
import ami.comun.util.Tiempo;
import java.nio.charset.StandardCharsets;

/**
 * Analiza una linea de telemetria directamente sobre los bytes, sin crear Strings por linea:
 * meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento
 * Es un objeto mutable y reutilizable: NO es seguro entre hilos (cada hilo usa el suyo).
 * La linea llega sin el fin de linea (\n o \r\n).
 */
public final class ParserLinea {
    /** El dataset real es de un solo anio; una fecha de otro anio es un error de datos, no se mezcla. */
    public static final int ANIO_POR_DEFECTO = 2025;
    private static final int CAMPOS = 7;
    private static final double[] POTENCIAS_10 = {1, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11, 1e12};

    private byte[] b;
    private int ini;
    private int fin;
    private final int[] desde = new int[CAMPOS];
    private final int[] hasta = new int[CAMPOS];
    private final int anioEsperado;

    public ParserLinea() {
        this(ANIO_POR_DEFECTO);
    }

    /** @param anioEsperado anio al que deben pertenecer todos los timestamps */
    public ParserLinea(int anioEsperado) {
        this.anioEsperado = anioEsperado;
    }

    /** Separa los 7 campos. Lanza IllegalArgumentException si la linea no tiene exactamente 7. */
    public void parsear(byte[] buffer, int inicio, int finExclusivo) {
        b = buffer;
        ini = inicio;
        fin = finExclusivo;
        int campo = 0;
        int comienzo = inicio;
        for (int i = inicio; i < finExclusivo; i++) {
            if (buffer[i] == ',') {
                if (campo >= CAMPOS - 1) {
                    throw lineaInvalida("tiene mas de " + CAMPOS + " campos");
                }
                desde[campo] = comienzo;
                hasta[campo] = i;
                campo++;
                comienzo = i + 1;
            }
        }
        if (campo != CAMPOS - 1) {
            throw lineaInvalida("no tiene " + CAMPOS + " campos");
        }
        desde[campo] = comienzo;
        hasta[campo] = finExclusivo;
    }

    /** Version cómoda para pruebas: analiza un String. */
    public void parsear(String linea) {
        byte[] bytes = linea.getBytes(StandardCharsets.UTF_8);
        parsear(bytes, 0, bytes.length);
    }

    // ---- Identificadores ----

    public String meterId() {
        return texto(0);
    }

    public String transformerId() {
        return texto(1);
    }

    public String codigoEvento() {
        return texto(6);
    }

    /** Copia el meter_id a {@code destino} (debe caber) y devuelve su longitud. */
    public int copiarDispositivo(byte[] destino) {
        int n = hasta[0] - desde[0];
        System.arraycopy(b, desde[0], destino, 0, n);
        return n;
    }

    public int longitudDispositivo() {
        return hasta[0] - desde[0];
    }

    /** Compara el meter_id de la linea con otro guardado en bytes. */
    public boolean dispositivoIgual(byte[] otro, int longitud) {
        int n = hasta[0] - desde[0];
        if (n != longitud) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (b[desde[0] + i] != otro[i]) {
                return false;
            }
        }
        return true;
    }

    /** Compara el codigo_evento con un codigo conocido, sin crear Strings. */
    public boolean codigoEs(byte[] codigo) {
        int n = hasta[6] - desde[6];
        if (n != codigo.length) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (b[desde[6] + i] != codigo[i]) {
                return false;
            }
        }
        return true;
    }

    public byte[] codigoBytes() {
        byte[] copia = new byte[hasta[6] - desde[6]];
        System.arraycopy(b, desde[6], copia, 0, copia.length);
        return copia;
    }

    // ---- Tiempo ----

    /** Mes (1 a 12) del timestamp; falla si el mes es invalido o el anio no es el esperado. */
    public int mes() {
        int s = desde[2];
        validarTimestamp(s);
        return dig(s + 5) * 10 + dig(s + 6);
    }

    /** Timestamp "yyyy-MM-dd HH:mm:ss" interpretado como UTC, en epoch ms. */
    public long tsMs() {
        int s = desde[2];
        validarTimestamp(s);
        int anio = dig(s) * 1000 + dig(s + 1) * 100 + dig(s + 2) * 10 + dig(s + 3);
        int mes = dig(s + 5) * 10 + dig(s + 6);
        int dia = dig(s + 8) * 10 + dig(s + 9);
        int hora = dig(s + 11) * 10 + dig(s + 12);
        int min = dig(s + 14) * 10 + dig(s + 15);
        int seg = dig(s + 17) * 10 + dig(s + 18);
        return Tiempo.epochMs(anio, mes, dia, hora, min, seg);
    }

    // ---- Valores numericos ----

    public double voltajeRms() {
        return decimal(3);
    }

    public double potenciaActivaKw() {
        return decimal(4);
    }

    public double energiaAcumuladaKwh() {
        return decimal(5);
    }

    /** Construye el SmartGrid.Lectura de la linea (tsEmision = 0). */
    public Lectura aLectura() {
        return new Lectura(meterId(), transformerId(), tsMs(), voltajeRms(), potenciaActivaKw(),
                energiaAcumuladaKwh(), codigoEvento(), 0L);
    }

    // ---- Internos ----

    private String texto(int campo) {
        return new String(b, desde[campo], hasta[campo] - desde[campo], StandardCharsets.UTF_8);
    }

    private void validarTimestamp(int s) {
        if (hasta[2] - s != 19 || b[s + 4] != '-' || b[s + 7] != '-' || b[s + 10] != ' '
                || b[s + 13] != ':' || b[s + 16] != ':') {
            throw lineaInvalida("el timestamp no tiene el formato yyyy-MM-dd HH:mm:ss");
        }
        int anio = dig(s) * 1000 + dig(s + 1) * 100 + dig(s + 2) * 10 + dig(s + 3);
        if (anio != anioEsperado) {
            throw lineaInvalida("el anio " + anio + " no es el del dataset (" + anioEsperado + ")");
        }
        int mes = dig(s + 5) * 10 + dig(s + 6);
        if (mes < 1 || mes > 12) {
            throw lineaInvalida("mes " + mes + " fuera de 1..12");
        }
    }

    private int dig(int pos) {
        int d = b[pos] - '0';
        if (d < 0 || d > 9) {
            throw lineaInvalida("digito esperado en el timestamp");
        }
        return d;
    }

    /**
     * Convierte "1234.56" a double sin crear Strings: mantisa entera / 10^decimales.
     * Con mantisas de hasta 15 digitos la division es exacta y da el mismo resultado que Double.parseDouble.
     * Si el campo trae algo raro (exponente, etc.) se usa Double.parseDouble.
     */
    private double decimal(int campo) {
        int i = desde[campo];
        int f = hasta[campo];
        boolean negativo = false;
        if (i < f && b[i] == '-') {
            negativo = true;
            i++;
        }
        long mantisa = 0;
        int decimales = 0;
        int digitos = 0;
        boolean punto = false;
        boolean raro = i >= f;
        for (; i < f && !raro; i++) {
            byte c = b[i];
            if (c == '.' && !punto) {
                punto = true;
            } else if (c >= '0' && c <= '9') {
                mantisa = mantisa * 10 + (c - '0');
                digitos++;
                if (punto) {
                    decimales++;
                }
            } else {
                raro = true;
            }
        }
        if (raro || digitos == 0 || digitos > 15 || decimales >= POTENCIAS_10.length) {
            try {
                return Double.parseDouble(texto(campo).trim());
            } catch (NumberFormatException e) {
                throw lineaInvalida("el campo " + (campo + 1) + " no es numerico: '" + texto(campo) + "'");
            }
        }
        double valor = mantisa / POTENCIAS_10[decimales];
        return negativo ? -valor : valor;
    }

    private IllegalArgumentException lineaInvalida(String motivo) {
        int n = Math.min(fin - ini, 200);
        return new IllegalArgumentException("Linea de telemetria invalida (" + motivo + "): '"
                + new String(b, ini, n, StandardCharsets.UTF_8) + "'");
    }
}
