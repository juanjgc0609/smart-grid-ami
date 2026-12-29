package ami.simulador.fuente;

import SmartGrid.Lectura;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Fuente sin dataset: genera lecturas plausibles, una cada 30 s de tiempo simulado, desde "desde" hasta "hasta".
 * Medidor: potencia entre 0,3 y 1,5 kW, voltaje alrededor de 120 V, energia acumulada que solo crece.
 * Macromedidor: suma de sus medidores x (1 + perdida). IMPORTANTE: como lee la ultima lectura de los medidores,
 * el emisor debe pedir primero las de los medidores y al final la del macromedidor en cada tick.
 * Es reproducible: la semilla se mezcla con el id del dispositivo.
 */
public final class FuenteSintetica implements FuenteDispositivo {
    private static final long PASO_MS = 30_000L;

    private final String dispositivoId;
    private final String transformerId;
    private final long desdeMs;
    private final long hastaMs;
    private final Random azar;
    private final List<FuenteSintetica> medidores;     // null en un medidor; la lista de sus medidores en el macro
    private final double perdida;
    private double energia;
    private long numeroLectura = 0;
    private Lectura ultima;

    /** Medidor. */
    public FuenteSintetica(String dispositivoId, String transformerId, long desdeMs, long hastaMs, long semilla) {
        this(dispositivoId, transformerId, desdeMs, hastaMs, semilla, null, 0.0);
    }

    /** Macromedidor: mide la suma de sus medidores mas una perdida (por ejemplo 0.035 = 3,5 %). */
    public static FuenteSintetica macro(String dispositivoId, String transformerId, long desdeMs, long hastaMs,
                                        long semilla, List<FuenteSintetica> medidores, double perdida) {
        return new FuenteSintetica(dispositivoId, transformerId, desdeMs, hastaMs, semilla, medidores, perdida);
    }

    private FuenteSintetica(String dispositivoId, String transformerId, long desdeMs, long hastaMs, long semilla,
                            List<FuenteSintetica> medidores, double perdida) {
        this.dispositivoId = dispositivoId;
        this.transformerId = transformerId;
        this.desdeMs = desdeMs;
        this.hastaMs = hastaMs;
        this.azar = new Random(semilla * 31 + dispositivoId.hashCode());
        this.medidores = medidores;
        this.perdida = perdida;
        this.energia = 1000 + azar.nextDouble() * 4000;     // lectura inicial del contador
    }

    @Override
    public String dispositivoId() {
        return dispositivoId;
    }

    /** Ultima lectura entregada (null antes de la primera). */
    Lectura ultima() {
        return ultima;
    }

    @Override
    public Lectura siguiente() {
        long ts = desdeMs + (numeroLectura + 1) * PASO_MS;      // la primera es a las 00:00:30, como el dataset
        if (ts >= hastaMs) {
            return null;
        }
        numeroLectura++;
        double voltaje = redondear(120 + azar.nextGaussian() * 1.5, 1);
        double potencia;
        if (medidores == null) {
            potencia = 0.3 + azar.nextDouble() * 1.2;
            energia += potencia * PASO_MS / 3_600_000.0;
            potencia = redondear(potencia, 3);
            energia = redondear(energia, 2);
        } else {
            double sumaPotencia = 0;
            double sumaEnergia = 0;
            for (FuenteSintetica m : medidores) {
                Lectura u = m.ultima();
                if (u == null || u.tsMedicion != ts) {
                    throw new IllegalStateException("El macromedidor " + dispositivoId + " necesita que sus medidores "
                            + "avancen antes que el en cada tick");
                }
                sumaPotencia += u.potenciaActivaKw;
                sumaEnergia += u.energiaAcumuladaKwh;
            }
            potencia = redondear(sumaPotencia * (1 + perdida), 3);
            energia = redondear(sumaEnergia * (1 + perdida), 2);
        }
        ultima = new Lectura(dispositivoId, transformerId, ts, voltaje, potencia, energia, "NORMAL", 0L);
        return ultima;
    }

    private static double redondear(double valor, int decimales) {
        return Double.parseDouble(String.format(Locale.ROOT, "%." + decimales + "f", valor));
    }

    @Override
    public void close() {
        // no tiene recursos
    }
}
