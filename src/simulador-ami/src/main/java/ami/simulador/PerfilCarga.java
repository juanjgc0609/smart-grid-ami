package ami.simulador;

/**
 * Perfil de carga: lista de tramos "segundos:factor" (por ejemplo 60:10,600:121,120:10).
 * El factor acelera el tiempo simulado: el periodo real entre lecturas es 30 s / factor.
 * Con factor 1 el simulador va en tiempo real (una lectura por dispositivo cada 30 s); con 121, unas 4 por segundo.
 * Sirve para el experimento de carga: calentamiento, pico sostenido y enfriamiento.
 */
public final class PerfilCarga {
    /** Periodo de medicion de los dispositivos reales. */
    public static final double PERIODO_BASE_SEG = 30.0;

    public static final double FACTOR_MINIMO = 30e9 / Long.MAX_VALUE;
    public static final double FACTOR_MAXIMO = 30e9;

    private final double[] duraciones;     // segundos de reloj de cada tramo
    private final double[] factores;
    private final double total;

    private PerfilCarga(double[] duraciones, double[] factores) {
        this.duraciones = duraciones;
        this.factores = factores;
        double suma = 0;
        for (double d : duraciones) {
            suma += d;
        }
        this.total = suma;
    }

    /** Un solo tramo que nunca termina (cuando no hay perfil, solo Simulador.Factor). */
    public static PerfilCarga constante(double factor) {
        if (factor < FACTOR_MINIMO || !Double.isFinite(factor) || factor > FACTOR_MAXIMO) {
            throw new IllegalArgumentException("El factor debe producir un periodo entre 1 ns y Long.MAX_VALUE ns (recibido " + factor + ")");
        }
        return new PerfilCarga(new double[] {Double.POSITIVE_INFINITY}, new double[] {factor});
    }

    /** Analiza "60:10,600:121,120:10". Lanza IllegalArgumentException con un mensaje claro si esta mal. */
    public static PerfilCarga parsear(String texto) {
        String[] partes = texto.trim().split(",", -1);
        double[] d = new double[partes.length];
        double[] f = new double[partes.length];
        for (int i = 0; i < partes.length; i++) {
            String tramo = partes[i].trim();
            String[] par = tramo.split(":", -1);
            if (par.length != 2) {
                throw new IllegalArgumentException("Tramo '" + tramo + "' invalido: se espera segundos:factor");
            }
            try {
                d[i] = Double.parseDouble(par[0].trim());
                f[i] = Double.parseDouble(par[1].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Tramo '" + tramo + "' invalido: segundos y factor deben ser numeros");
            }
            if (!(d[i] > 0) || f[i] < FACTOR_MINIMO || !Double.isFinite(d[i]) || !Double.isFinite(f[i]) || f[i] > FACTOR_MAXIMO) {
                throw new IllegalArgumentException("Tramo '" + tramo + "' invalido: segundos y factor deben ser mayores que 0");
            }
        }
        return new PerfilCarga(d, f);
    }

    public int tramos() {
        return duraciones.length;
    }

    public double duracionTramoSeg(int i) {
        return duraciones[i];
    }

    public double factorTramo(int i) {
        return factores[i];
    }

    /** Ticks que se esperan en el tramo i: segundos x factor / 30. */
    public double ticksEsperados(int i) {
        return duraciones[i] * factores[i] / PERIODO_BASE_SEG;
    }

    /** Integral de la tasa nominal hasta el limite de reloj. */
    public double ticksEsperados(double limiteSeg) {
        double restantes = Math.min(limiteSeg, total), ticks = 0;
        for (int i = 0; i < duraciones.length && restantes > 0; i++) {
            double d = Math.min(restantes, duraciones[i]);
            ticks += d == duraciones[i] ? ticksEsperados(i) : d * factores[i] / PERIODO_BASE_SEG;
            restantes -= d;
        }
        return ticks;
    }

    /** Duracion total en segundos (infinita si es constante). */
    public double duracionTotalSeg() {
        return total;
    }

    public boolean terminado(double segundos) {
        return segundos >= total;
    }

    /** Factor vigente "segundos" despues de empezar; pasado el ultimo tramo se queda con el ultimo factor. */
    public double factorEn(double segundos) {
        double fin = 0;
        for (int i = 0; i < duraciones.length; i++) {
            fin += duraciones[i];
            if (segundos < fin) {
                return factores[i];
            }
        }
        return factores[factores.length - 1];
    }

    /** Periodo entre ticks, en nanosegundos de reloj, en ese instante. */
    public long periodoNs(double segundos) {
        return Math.max(1, (long) (PERIODO_BASE_SEG * 1e9 / factorEn(segundos)));
    }
}
