package ami.comun.analitica;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.Locale;

/**
 * Mide lo que piden los experimentos de la analitica: tiempo de CPU del proceso, pico de memoria
 * y carga de la maquina. Se crea al empezar la corrida y se consulta al terminar.
 */
public final class MedidorRecursos {
    private final long cpuInicioNs;

    public MedidorRecursos() {
        cpuInicioNs = cpuProcesoNs();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            pool.resetPeakUsage();               // el pico se cuenta desde este momento
        }
    }

    /**
     * Tiempo de CPU consumido por todo el proceso desde que se creo el medidor (ms).
     * Devuelve -1 si la JVM no lo entrega (no se confunde con "0 ms").
     */
    public long cpuMs() {
        if (cpuInicioNs < 0) {
            return -1;
        }
        return Math.max(0, cpuProcesoNs() - cpuInicioNs) / 1_000_000L;
    }

    /** Pico de memoria del heap (suma de los picos de sus pools) en MB. */
    public long memPicoMb() {
        long bytes = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) {
                bytes += pool.getPeakUsage().getUsed();
            }
        }
        return bytes / (1024L * 1024L);
    }

    /** Carga promedio del sistema (1 min) como texto; "n/d" si el sistema operativo no la entrega (Windows). */
    public static String cargaMaquina() {
        double carga = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        return carga < 0 ? "n/d" : String.format(Locale.ROOT, "%.2f", carga);
    }

    /** Usa com.sun.management.OperatingSystemMXBean, propia del JDK de Oracle/OpenJDK (no es API estandar de Java). */
    private static long cpuProcesoNs() {
        java.lang.management.OperatingSystemMXBean so = ManagementFactory.getOperatingSystemMXBean();
        if (so instanceof com.sun.management.OperatingSystemMXBean) {
            return ((com.sun.management.OperatingSystemMXBean) so).getProcessCpuTime();   // -1 si no esta disponible
        }
        return -1;
    }
}
