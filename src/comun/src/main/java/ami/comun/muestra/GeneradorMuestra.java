package ami.comun.muestra;

import SmartGrid.BalanceTransformador;
import ami.comun.analitica.MetodoEnergia;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.util.Tiempo;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Genera una muestra sintetica con los mismos 6 CSV, cabeceras, formato numerico y orden del dataset real:
 * por mes; dentro del mes, por transformador (primero sus medidores SM y al final su macromedidor);
 * dentro de cada dispositivo, por tiempo. Asi cada dispositivo aparece en un bloque por mes.
 * LIMITE DE MEMORIA: antes de escribir se guardan en memoria TODAS las series (voltaje, potencia, energia y caida
 * de cada dispositivo en cada instante), asi que la memoria es proporcional a dispositivos x instantes (unos 25 bytes
 * por valor). Esta pensado para muestras pequenas de prueba, no para generar un ano completo; si dispositivos x
 * instantes supera 20 millones, generar() lanza IllegalArgumentException con un mensaje claro.
 * Valores inventados: cada macromedidor mide la suma de sus medidores mas una perdida
 * (un transformador "fraudulento" pierde mucho mas). Por defecto abarca un cambio de mes (31 ene - 1 feb).
 *
 * La referencia (balance_mensual_referencia.csv) se calcula AQUI, de forma independiente de
 * CalculadorBalance, a partir de los mismos numeros que se escriben en la telemetria.
 *
 * Uso: GeneradorMuestra <carpeta salida> [circuitos] [transformadoresPorCircuito] [medidoresPorTransformador]
 *                       [fechaInicial yyyy-MM-dd] [dias] [semilla] [metodoEnergia]
 */
public final class GeneradorMuestra {
    private static final String CABECERA_TELEMETRIA =
            "meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento";
    private static final int LECTURAS_POR_DIA = 2880;      // una cada 30 s
    // Tope de (dispositivos x instantes): cada valor ocupa unos 25 bytes (3 double y 1 boolean), asi que 20 millones
    // son unos 500 MB de memoria. Evita agotar el heap con una muestra mal pedida.
    private static final long MAX_VALORES_EN_MEMORIA = 20_000_000L;
    // etiquetas de clasificacion (copiadas a proposito, no se importan de ClasificadorPerdidas)
    private static final String ETIQUETA_NORMAL = "NORMAL (Pérdidas técnicas operativas)";
    private static final String ETIQUETA_ALTO = "ALTO RIESGO (Pérdidas no técnicas / Fraude severo)";
    private static final double UMBRAL_ALTO_PCT = 10.0;

    /** Parametros de la muestra (con los valores por defecto). */
    public static final class Parametros {
        public int circuitos = 2;
        public int transformadoresPorCircuito = 2;
        public int medidoresPorTransformador = 8;
        public LocalDate fechaInicial = LocalDate.of(2025, 1, 31);
        public int dias = 2;
        public long semilla = 42L;
        /** Metodo con el que el generador calcula SU referencia. */
        public MetodoEnergia metodoEnergia = MetodoEnergia.ULTIMA_MENOS_PRIMERA;
    }

    /** Lo que se generó, para que las pruebas lo comparen. */
    public static final class Resultado {
        public Path carpeta;
        public long filasTelemetria;
        public String transformadorFraudulento;
        public MetodoEnergia metodoEnergia;
        public List<BalanceTransformador> referencia = new ArrayList<>();
    }

    private GeneradorMuestra() { }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("Uso: GeneradorMuestra <carpeta salida> [circuitos] [transformadoresPorCircuito] "
                    + "[medidoresPorTransformador] [fechaInicial yyyy-MM-dd] [dias] [semilla] [metodoEnergia]");
            System.exit(2);
        }
        Parametros p = new Parametros();
        if (args.length > 1) p.circuitos = Integer.parseInt(args[1]);
        if (args.length > 2) p.transformadoresPorCircuito = Integer.parseInt(args[2]);
        if (args.length > 3) p.medidoresPorTransformador = Integer.parseInt(args[3]);
        if (args.length > 4) p.fechaInicial = LocalDate.parse(args[4]);
        if (args.length > 5) p.dias = Integer.parseInt(args[5]);
        if (args.length > 6) p.semilla = Long.parseLong(args[6]);
        if (args.length > 7) p.metodoEnergia = MetodoEnergia.valueOf(args[7]);
        Resultado r = generar(Paths.get(args[0]), p);
        System.out.println("Muestra generada en " + r.carpeta + ": " + r.filasTelemetria + " filas de telemetria, "
                + "transformador fraudulento " + r.transformadorFraudulento);
    }

    public static Resultado generar(Path carpeta, Parametros p) throws IOException {
        Files.createDirectories(carpeta);
        Random azar = new Random(p.semilla);
        int nTr = p.circuitos * p.transformadoresPorCircuito;
        int nMed = p.medidoresPorTransformador;
        int ticks = p.dias * LECTURAS_POR_DIA;
        int nDisp = nTr * nMed + nTr;                 // indice de dispositivo: medidores t*nMed+m, macro nTr*nMed+t
        if ((long) nDisp * ticks > MAX_VALORES_EN_MEMORIA) {      // se valida ANTES de reservar memoria
            throw new IllegalArgumentException("La muestra pedida es demasiado grande para generarla en memoria: "
                    + nDisp + " dispositivos x " + ticks + " instantes = " + ((long) nDisp * ticks)
                    + " valores (maximo " + MAX_VALORES_EN_MEMORIA + "). Reduzca dispositivos o dias.");
        }

        // ---- topologia ----
        String[] circuitoDe = new String[nTr];
        String[] idTr = new String[nTr];
        String[] idMacro = new String[nTr];
        for (int c = 0; c < p.circuitos; c++) {
            for (int j = 0; j < p.transformadoresPorCircuito; j++) {
                int t = c * p.transformadoresPorCircuito + j;
                circuitoDe[t] = String.format(Locale.ROOT, "MT-%02d", c + 1);
                idTr[t] = "T-" + ((c + 1) * 100 + j + 1);
                idMacro[t] = "MACRO-" + idTr[t];
            }
        }
        int fraudulento = nTr > 1 ? 1 : 0;

        escribirTopologia(carpeta, p, circuitoDe, idTr, idMacro);

        // ---- instantes de las lecturas: 00:00:30 del primer dia hasta 23:59:30 del ultimo ----
        long inicioMs = Tiempo.epochMs(p.fechaInicial.getYear(), p.fechaInicial.getMonthValue(),
                p.fechaInicial.getDayOfMonth(), 0, 0, 0);
        String[] textoTs = new String[ticks];
        int[] mesTick = new int[ticks];
        for (int k = 0; k < ticks; k++) {
            long ms = inicioMs + 30_000L * (k + 1);
            textoTs[k] = Tiempo.formato(ms);
            mesTick[k] = Tiempo.mes(ms);
        }

        // ---- valores de la telemetria ----
        // Se calculan en el orden "dispositivo primero" (todos los SM y luego los MACRO) para que el Random produzca
        // los mismos valores por (dispositivo, instante) que antes; el archivo se escribe despues en el orden real.
        double[] perdida = new double[nTr];
        for (int t = 0; t < nTr; t++) {
            perdida[t] = (t == fraudulento) ? 0.20 : 0.03 + 0.01 * azar.nextDouble();
        }
        double[][] potenciaMacro = new double[nTr][ticks];
        // estadisticas por dispositivo y mes, calculadas aqui mismo con lo que se escribe
        double[][] primeraMed = new double[nTr * nMed][13];
        double[][] ultimaMed = new double[nTr * nMed][13];
        int[][] cuentaMed = new int[nTr * nMed][13];
        double[][] primeraMacro = new double[nTr][13];
        double[][] ultimaMacro = new double[nTr][13];
        int[][] cuentaMacro = new int[nTr][13];

        String[] idDisp = new String[nDisp];
        double[][] valVoltaje = new double[nDisp][ticks];
        double[][] valPotencia = new double[nDisp][ticks];
        double[][] valEnergia = new double[nDisp][ticks];
        boolean[][] valCaida = new boolean[nDisp][ticks];

        long filas = 0;
        {
            int numeroMedidor = 0;
            for (int t = 0; t < nTr; t++) {
                for (int m = 0; m < nMed; m++) {
                    numeroMedidor++;
                    int idx = t * nMed + m;
                    String id = String.format(Locale.ROOT, "SM-%04d", numeroMedidor);
                    idDisp[idx] = id;
                    double base = 0.4 + 1.2 * azar.nextDouble();
                    double energia = 1000 + 4000 * azar.nextDouble();
                    for (int k = 0; k < ticks; k++) {
                        double potencia = redondear(base * (0.8 + 0.4 * azar.nextDouble()), 3);
                        potenciaMacro[t][k] += potencia;
                        energia += potencia * 30.0 / 3600.0;
                        double energiaEscrita = redondear(energia, 2);
                        sortear(azar, idx, k, potencia, energiaEscrita, valVoltaje, valPotencia, valEnergia, valCaida);
                        acumular(primeraMed[idx], ultimaMed[idx], cuentaMed[idx], mesTick[k], energiaEscrita);
                    }
                }
            }
            for (int t = 0; t < nTr; t++) {
                int idx = nTr * nMed + t;
                idDisp[idx] = idMacro[t];
                double energia = 100_000 + 300_000 * azar.nextDouble();
                for (int k = 0; k < ticks; k++) {
                    double potencia = redondear(potenciaMacro[t][k] * (1.0 + perdida[t]), 3);
                    energia += potencia * 30.0 / 3600.0;
                    double energiaEscrita = redondear(energia, 2);
                    sortear(azar, idx, k, potencia, energiaEscrita, valVoltaje, valPotencia, valEnergia, valCaida);
                    acumular(primeraMacro[t], ultimaMacro[t], cuentaMacro[t], mesTick[k], energiaEscrita);
                }
            }
        }

        // ---- escritura en el orden del archivo real: mes, transformador (medidores y luego macro), tiempo ----
        try (BufferedWriter w = Files.newBufferedWriter(carpeta.resolve(ArchivosDataset.TELEMETRIA),
                StandardCharsets.UTF_8)) {
            w.write(CABECERA_TELEMETRIA + "\n");
            int k = 0;
            while (k < ticks) {
                int mes = mesTick[k];
                int fin = k;
                while (fin < ticks && mesTick[fin] == mes) {
                    fin++;                              // los ticks de un mes son consecutivos
                }
                for (int t = 0; t < nTr; t++) {
                    for (int m = 0; m <= nMed; m++) {
                        int idx = (m < nMed) ? t * nMed + m : nTr * nMed + t;
                        for (int i = k; i < fin; i++) {
                            w.write(linea("%s,%s,%s,%.1f,%.3f,%.2f,%s", idDisp[idx], idTr[t], textoTs[i],
                                    valVoltaje[idx][i], valPotencia[idx][i], valEnergia[idx][i],
                                    valCaida[idx][i] ? "VOLTAGE_SAG" : "NORMAL"));
                            filas++;
                        }
                    }
                }
                k = fin;
            }
        }

        // ---- referencia, calculada de forma independiente ----
        Resultado res = new Resultado();
        res.carpeta = carpeta;
        res.filasTelemetria = filas;
        res.transformadorFraudulento = idTr[fraudulento];
        res.metodoEnergia = p.metodoEnergia;
        boolean[] mesPresente = new boolean[13];
        for (int k = 0; k < ticks; k++) {
            mesPresente[mesTick[k]] = true;
        }
        StringBuilder csvRef = new StringBuilder("mes,nombre_mes,circuit_id,transformer_id,energia_inyectada_kwh,"
                + "energia_registrada_medidores_kwh,perdidas_totales_kwh,porcentaje_perdidas,"
                + "clasificacion_analitica\n");
        for (int mes = 1; mes <= 12; mes++) {
            if (!mesPresente[mes]) {
                continue;
            }
            for (int t = 0; t < nTr; t++) {
                double inyectada = redondear(energiaMes(primeraMacro[t], ultimaMacro[t], cuentaMacro[t], mes,
                        p.metodoEnergia), 2);
                double suma = 0;
                for (int m = 0; m < nMed; m++) {
                    int idx = t * nMed + m;
                    suma += energiaMes(primeraMed[idx], ultimaMed[idx], cuentaMed[idx], mes, p.metodoEnergia);
                }
                double medidores = redondear(suma, 2);
                double perdidas = redondear(inyectada - medidores, 2);
                double pct = redondear(perdidas / inyectada * 100.0, 2);
                String clase = pct >= UMBRAL_ALTO_PCT ? ETIQUETA_ALTO : ETIQUETA_NORMAL;

                BalanceTransformador b = new BalanceTransformador();
                b.transformerId = idTr[t];
                b.circuitId = circuitoDe[t];
                b.mes = mes;
                b.energiaInyectadaKwh = inyectada;
                b.energiaMedidoresKwh = medidores;
                b.perdidasKwh = perdidas;
                b.porcentajePerdidas = pct;
                b.clasificacion = clase;
                res.referencia.add(b);
                csvRef.append(linea("%d,%s,%s,%s,%.2f,%.2f,%.2f,%.2f,%s", mes,
                        Month.of(mes).getDisplayName(TextStyle.FULL, Locale.ENGLISH), circuitoDe[t], idTr[t],
                        inyectada, medidores, perdidas, pct, clase));
            }
        }
        Files.writeString(carpeta.resolve(ArchivosDataset.REFERENCIA), csvRef.toString(), StandardCharsets.UTF_8);

        escribirCuadrillas(carpeta, p, idTr, fraudulento, nMed);
        return res;
    }

    // ---- auxiliares ----

    /** Decide si la lectura es una caida de voltaje y guarda sus valores (consume el Random igual que siempre). */
    private static void sortear(Random azar, int dispositivo, int tick, double potencia, double energia,
                                double[][] voltaje, double[][] potenciaOut, double[][] energiaOut, boolean[][] caidaOut) {
        boolean caida = azar.nextDouble() < 0.01;
        voltaje[dispositivo][tick] = caida ? redondear(100.0 + 8.0 * azar.nextDouble(), 1)
                                           : redondear(119.0 + 2.0 * azar.nextDouble(), 1);
        potenciaOut[dispositivo][tick] = potencia;
        energiaOut[dispositivo][tick] = energia;
        caidaOut[dispositivo][tick] = caida;
    }

    /** Formatea con punto decimal (Locale.ROOT) y termina en LF, como el archivo real. */
    private static String linea(String formato, Object... valores) {
        return String.format(Locale.ROOT, formato, valores) + "\n";
    }

    private static void acumular(double[] primera, double[] ultima, int[] cuenta, int mes, double energia) {
        if (cuenta[mes] == 0) {
            primera[mes] = energia;
        }
        ultima[mes] = energia;
        cuenta[mes]++;
    }

    /** Energia del mes de un dispositivo segun el metodo (definicion propia del generador). */
    private static double energiaMes(double[] primera, double[] ultima, int[] cuenta, int mes, MetodoEnergia metodo) {
        if (cuenta[mes] == 0) {
            return 0;
        }
        if (metodo == MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR && mes > 1 && cuenta[mes - 1] > 0) {
            return ultima[mes] - ultima[mes - 1];
        }
        return ultima[mes] - primera[mes];
    }

    private static double redondear(double valor, int decimales) {
        double f = Math.pow(10, decimales);
        return Math.round(valor * f) / f;
    }

    private static void escribirTopologia(Path carpeta, Parametros p, String[] circuitoDe, String[] idTr,
                                          String[] idMacro) throws IOException {
        StringBuilder circ = new StringBuilder("circuit_id,nombre,subestacion_id,zona,tension_nominal_kv\n");
        for (int c = 0; c < p.circuitos; c++) {
            String id = String.format(Locale.ROOT, "MT-%02d", c + 1);
            circ.append(linea("%s,Circuito %s Muestra,SUB-MUESTRA-%02d,"
                    + "Comuna %d (Zona Muestra / Santa Mónica),13.2", id, id, c + 1, c + 1));
        }
        Files.writeString(carpeta.resolve(ArchivosDataset.CIRCUITOS), circ.toString(), StandardCharsets.UTF_8);

        StringBuilder tr = new StringBuilder(
                "transformer_id,circuit_id,macromedidor_id,capacidad_kva,latitud,longitud,barrio\n");
        for (int t = 0; t < idTr.length; t++) {
            tr.append(linea("%s,%s,%s,75.0,%.6f,%.6f,Sector-%s-S%02d", idTr[t], circuitoDe[t],
                    idMacro[t], 3.46 + 0.001 * t, -76.51 - 0.001 * t, circuitoDe[t], t + 1));
        }
        Files.writeString(carpeta.resolve(ArchivosDataset.TRANSFORMADORES), tr.toString(), StandardCharsets.UTF_8);

        String[] tipos = {"Residencial", "Comercial", "Industrial"};
        StringBuilder med = new StringBuilder("meter_id,transformer_id,tipo_usuario,latitud,longitud,estrato\n");
        int numero = 0;
        for (int t = 0; t < idTr.length; t++) {
            for (int m = 0; m < p.medidoresPorTransformador; m++) {
                numero++;
                med.append(linea("SM-%04d,%s,%s,%.6f,%.6f,%d", numero, idTr[t],
                        tipos[m % 3], 3.46 + 0.001 * t + 0.0001 * m, -76.51 - 0.001 * t, 1 + m % 6));
            }
        }
        Files.writeString(carpeta.resolve(ArchivosDataset.MEDIDORES), med.toString(), StandardCharsets.UTF_8);
    }

    /** Tres reportes de campo; uno trae el macromedidor mal escrito (MACRO-T101 sin guion). */
    private static void escribirCuadrillas(Path carpeta, Parametros p, String[] idTr, int fraudulento, int nMed)
            throws IOException {
        LocalDate dia0 = p.fechaInicial;
        LocalDate dia1 = p.dias > 1 ? p.fechaInicial.plusDays(1) : p.fechaInicial;
        String macroMalo = "MACRO-T" + idTr[0].substring(2);            // "MACRO-T101"
        String medidorFraude = String.format(Locale.ROOT, "SM-%04d", fraudulento * nMed + 1);
        StringBuilder sb = new StringBuilder(
                "id_reporte,fecha_hora,tecnico_id,transformer_id,meter_id,tipo_evento,prioridad,estado_atencion\n");
        sb.append("REP-S-0001,").append(dia0).append(" 09:30:00,CUAD-01,").append(idTr[0])
                .append(",SM-0002,fusible primario fundido,Alta,NORMALIZADO\n");
        sb.append("REP-S-0002,").append(dia1).append(" 10:00:00,CUAD-02,").append(idTr[0]).append(',')
                .append(macroMalo).append(",revision de macromedidor,Media,PENDIENTE\n");
        sb.append("REP-S-0003,").append(dia0).append(" 14:15:00,CUAD-01,").append(idTr[fraudulento]).append(',')
                .append(medidorFraude).append(",conexion irregular detectada,Alta,EN_PROCESO\n");
        Files.writeString(carpeta.resolve(ArchivosDataset.CUADRILLAS), sb.toString(), StandardCharsets.UTF_8);
    }
}
