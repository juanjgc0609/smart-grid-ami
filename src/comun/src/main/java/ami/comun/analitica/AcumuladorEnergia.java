package ami.comun.analitica;

/**
 * Para UN dispositivo guarda, por mes (1 a 12), la primera y la ultima energia acumulada
 * y cuantas lecturas hubo. Con eso se calcula la energia del mes segun el MetodoEnergia.
 *
 * Comportamiento conocido de ULTIMA_MENOS_ULTIMA_MES_ANTERIOR: si el dispositivo no tiene lecturas del mes anterior,
 * se usa la PRIMERA lectura del mes como base (como ULTIMA_MENOS_PRIMERA). Esto ocurre siempre en enero (no hay
 * diciembre anterior en el dataset) y en cualquier dispositivo sin ese mes anterior. Si al medidor le falta el mes
 * anterior y al macromedidor no (o al reves), cada uno usa una base distinta y el balance de ese mes tiene un sesgo.
 */
public final class AcumuladorEnergia {
    private final double[] primera = new double[13];
    private final double[] ultima = new double[13];
    private final int[] lecturas = new int[13];

    /** Se llama con cada lectura del dispositivo, en orden de tiempo. */
    public void agregar(int mes, double energiaAcumuladaKwh) {
        if (mes < 1 || mes > 12) {
            throw new IllegalArgumentException("Mes fuera de rango: " + mes);
        }
        if (lecturas[mes] == 0) {
            primera[mes] = energiaAcumuladaKwh;
        }
        ultima[mes] = energiaAcumuladaKwh;
        lecturas[mes]++;
    }

    public int lecturas(int mes) {
        return lecturas[mes];
    }

    /** Energia consumida/inyectada en el mes (sin redondear). Requiere lecturas(mes) > 0. */
    public double energiaDelMes(int mes, MetodoEnergia metodo) {
        if (lecturas[mes] == 0) {
            return 0.0;
        }
        switch (metodo) {
            case ULTIMA_MENOS_ULTIMA_MES_ANTERIOR:
                double base = (mes > 1 && lecturas[mes - 1] > 0) ? ultima[mes - 1] : primera[mes];
                return ultima[mes] - base;
            case ULTIMA_MENOS_PRIMERA:
            default:
                return ultima[mes] - primera[mes];
        }
    }
}
