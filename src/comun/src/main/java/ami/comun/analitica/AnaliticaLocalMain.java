package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import SmartGrid.ResultadoAnalitica;
import ami.comun.csv.LectorReferenciaCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.IndiceTelemetria;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Corre la analitica en un solo hilo, sin Ice, y la valida contra balance_mensual_referencia.csv.
 * Sirve para la primera corrida real y para decidir el MetodoEnergia.
 * Uso: AnaliticaLocalMain <carpeta dataset> <carpeta indice> <ULTIMA_MENOS_PRIMERA|ULTIMA_MENOS_ULTIMA_MES_ANTERIOR>
 *                         [todos|T-101,T-102] [mesDesde] [mesHasta] [toleranciaKwh, 1.0 por defecto]
 *
 * Termina con codigo 1 si el indice esta incompleto o no corresponde al CSV, o si en una corrida completa
 * ("todos" y meses 1 a 12) faltan filas de la referencia o sobran calculadas: una corrida incompleta no se
 * aprueba en silencio.
 */
public final class AnaliticaLocalMain {
    /** [dato del dataset real, a confirmar: 80 transformadores x 12 meses]. Solo se imprime como recordatorio. */
    private static final int FILAS_REFERENCIA_ANIO_COMPLETO = 960;

    private AnaliticaLocalMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("Uso: AnaliticaLocalMain <carpeta dataset> <carpeta indice> <metodoEnergia> "
                    + "[todos|T-101,T-102] [mesDesde] [mesHasta] [toleranciaKwh]");
            System.exit(2);
        }
        Path dataset = Paths.get(args[0]);
        Path carpetaIndice = Paths.get(args[1]);
        MetodoEnergia metodo = MetodoEnergia.valueOf(args[2]);
        List<String> transformadores = null;                     // null = todos
        if (args.length > 3 && !args[3].equalsIgnoreCase("todos")) {
            transformadores = new ArrayList<>(Arrays.asList(args[3].split(",")));
        }
        int mesDesde = args.length > 4 ? Integer.parseInt(args[4]) : 1;
        int mesHasta = args.length > 5 ? Integer.parseInt(args[5]) : 12;
        double toleranciaKwh = args.length > 6 ? Double.parseDouble(args[6]) : 1.0;   // igual que Ami.ToleranciaKwh
        boolean corridaCompleta = transformadores == null && mesDesde == 1 && mesHasta == 12;

        ConfigAnalitica config = ConfigAnalitica.porDefecto(metodo);
        IndiceTelemetria indice;
        try {
            // exige la marca final del indice y que el CSV tenga el tamano con que se construyo
            indice = IndiceTelemetria.cargar(carpetaIndice, dataset.resolve(ArchivosDataset.TELEMETRIA));
        } catch (IOException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(1);
            return;
        }
        String idCorrida = "local-" + metodo.name().toLowerCase(Locale.ROOT) + "-" + System.currentTimeMillis();

        long inicio = System.nanoTime();
        ResultadoAnalitica res = EjecutorSecuencial.ejecutar(dataset, indice, config, mesDesde, mesHasta,
                transformadores, idCorrida);
        long ms = (System.nanoTime() - inicio) / 1_000_000L;

        // La referencia se lee y se filtra UNA sola vez (meses y transformadores pedidos) y esa se usa para todo
        List<BalanceTransformador> referencia = ValidadorReferencia.filtrar(
                LectorReferenciaCsv.leer(dataset.resolve(ArchivosDataset.REFERENCIA)), mesDesde, mesHasta, transformadores);
        ValidadorReferencia.Resultado v =
                ValidadorReferencia.validar(Arrays.asList(res.porTransformador), referencia, toleranciaKwh);
        // mismo conteo que el monolito y el maestro
        res.filasSinCuadrar = v.sinCuadrar();
        Path salidaValidacion = carpetaIndice.resolve("validacion_" + idCorrida + ".csv");
        v.escribirCsv(salidaValidacion);

        int conMedidoresIncompletos = 0;
        for (BalanceTransformador b : res.porTransformador) {
            if (b.medidoresConDatos < b.medidoresEsperados) {
                conMedidoresIncompletos++;
            }
        }

        System.out.println("Metodo de energia: " + metodo);
        System.out.println("Tolerancia (kWh): " + toleranciaKwh);
        System.out.println("Balances calculados: " + res.porTransformador.length);
        System.out.println("Balances con menos medidores con datos que esperados: " + conMedidoresIncompletos);
        System.out.println("Filas comparadas con la referencia: " + v.filasComparadas
                + " (calculadas sin referencia: " + v.filasSinReferencia + ")");
        System.out.println("Filas de la referencia sin calculo: " + v.filasReferenciaSinCalculo);
        String recordatorio = "";
        if (corridaCompleta) {
            // Solo con el ano completo (todos los transformadores, meses 1 a 12) tiene sentido el recordatorio
            recordatorio = " (el dataset real debe dar " + FILAS_REFERENCIA_ANIO_COMPLETO + " de "
                    + FILAS_REFERENCIA_ANIO_COMPLETO + ")";
        }
        System.out.println("Cobertura de la referencia (del rango pedido): " + v.filasComparadas + " de " + referencia.size()
                + recordatorio);
        System.out.println("Filas que cuadran: " + v.filasQueCuadran);
        System.out.println("Filas sin cuadrar (diferencias + sin referencia + referencia sin calculo, del rango pedido): "
                + res.filasSinCuadrar);
        System.out.println(String.format(Locale.ROOT, "Maxima diferencia (kWh): %.4f", v.maximaDiferenciaKwh));
        boolean[] mesCalculado = new boolean[13];
        for (BalanceTransformador b : res.porTransformador) {
            mesCalculado[b.mes] = true;
        }
        for (int mes = 1; mes <= 12; mes++) {
            if (mesCalculado[mes]) {
                System.out.println(String.format(Locale.ROOT, "  mes %2d: maxima diferencia %.4f kWh", mes,
                        v.maximaDiferenciaPorMes[mes]));
            }
        }
        System.out.println("Transformadores criticos: " + Arrays.toString(res.transformadoresCriticos));
        System.out.println("Circuitos criticos: " + Arrays.toString(res.circuitosCriticos));
        System.out.println("Tiempo total (ms): " + ms + " (analitica: " + res.duracionMs + ")");
        System.out.println("Detalle de lo que no cuadra: " + salidaValidacion);

        if (corridaCompleta && (v.filasReferenciaSinCalculo > 0 || v.filasSinReferencia > 0)) {
            System.err.println("ATENCION: corrida completa incompleta: " + v.filasReferenciaSinCalculo
                    + " filas de la referencia sin calculo y " + v.filasSinReferencia
                    + " filas calculadas sin referencia");
            System.exit(1);
        }
    }
}
