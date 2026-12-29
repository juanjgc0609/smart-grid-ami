package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import ami.comun.csv.LectorReferenciaCsv;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compara el balance calculado con balance_mensual_referencia.csv.
 * Una fila cuadra si cada energia difiere a lo sumo la tolerancia (kWh) y la clasificacion es la misma.
 * La tolerancia por defecto de validar(calculados, referencia) es 0,01 kWh; los servicios usan Ami.ToleranciaKwh.
 * Se comparan las filas calculadas con la referencia en los DOS sentidos: las calculadas sin referencia
 * (filasSinReferencia) y las de la referencia que nadie calculo (filasReferenciaSinCalculo). En un subconjunto
 * de transformadores o meses la segunda cifra es normal; en una corrida completa debe ser 0.
 */
public final class ValidadorReferencia {
    public static final double TOLERANCIA_KWH = 0.01;
    private static final double EPSILON = 1e-9;      // ruido de coma flotante

    /** Resultado de la comparacion. */
    public static final class Resultado {
        public int filasComparadas;
        public int filasQueCuadran;
        public int filasSinReferencia;               // calculadas que no existen en la referencia
        public int filasReferenciaSinCalculo;        // de la referencia, sin fila calculada
        public double maximaDiferenciaKwh;
        /** Diferencia maxima (kWh) por mes; el indice es el mes (1 a 12), la posicion 0 no se usa. */
        public final double[] maximaDiferenciaPorMes = new double[13];
        /** Filas que no cuadran, ya en formato CSV (sin cabecera). */
        public final List<String> filasQueNoCuadran = new ArrayList<>();

        public int diferencias() {
            return filasComparadas - filasQueCuadran;
        }

        /** Filas sin cuadrar: diferencias + calculadas sin referencia + referencia sin calculo. */
        public int sinCuadrar() {
            return diferencias() + filasSinReferencia + filasReferenciaSinCalculo;
        }

        /** Escribe validacion_<idCorrida>.csv con las filas que no cuadran. */
        public void escribirCsv(Path archivo) throws IOException {
            StringBuilder sb = new StringBuilder(CABECERA).append('\n');
            for (String f : filasQueNoCuadran) {
                sb.append(f).append('\n');
            }
            Files.writeString(archivo, sb.toString(), StandardCharsets.UTF_8);
        }
    }

    private static final String CABECERA = "transformer_id,mes,inyectada_calc,inyectada_ref,medidores_calc,"
            + "medidores_ref,perdidas_calc,perdidas_ref,clasificacion_calc,clasificacion_ref";

    private ValidadorReferencia() { }

    public static Resultado validar(List<BalanceTransformador> calculados, List<BalanceTransformador> referencia) {
        return validar(calculados, referencia, TOLERANCIA_KWH);
    }

    /**
     * Cuenta las filas sin cuadrar de una corrida: diferencias + calculadas sin referencia + referencia sin calculo.
     * Solo se usan las filas de la referencia del rango de meses y de los transformadores pedidos
     * (transformadores null o vacio = todos). Devuelve -1 si no existe el archivo de referencia.
     * Lo usan igual el monolito y el maestro; AnaliticaLocalMain usa filtrar() y Resultado.sinCuadrar() (mismo conteo).
     */
    public static int contarSinCuadrar(Path archivoReferencia, List<BalanceTransformador> calculados,
            int mesDesde, int mesHasta, Collection<String> transformadores, double toleranciaKwh) throws IOException {
        if (!Files.exists(archivoReferencia)) {
            return -1;
        }
        List<BalanceTransformador> filas = filtrar(LectorReferenciaCsv.leer(archivoReferencia), mesDesde, mesHasta,
                transformadores);
        return validar(calculados, filas, toleranciaKwh).sinCuadrar();
    }

    /** Deja de la referencia solo los meses mesDesde..mesHasta y los transformadores pedidos (null o vacio = todos). */
    public static List<BalanceTransformador> filtrar(List<BalanceTransformador> referencia, int mesDesde, int mesHasta,
            Collection<String> transformadores) {
        Set<String> seleccion = transformadores == null ? Set.of() : new HashSet<>(transformadores);
        return referencia.stream()
                .filter(b -> b.mes >= mesDesde && b.mes <= mesHasta
                        && (seleccion.isEmpty() || seleccion.contains(b.transformerId)))
                .toList();
    }

    /** toleranciaKwh: diferencia absoluta maxima de energia para que una fila cuadre. */
    public static Resultado validar(List<BalanceTransformador> calculados, List<BalanceTransformador> referencia,
            double toleranciaKwh) {
        Map<String, BalanceTransformador> porClave = new HashMap<>();
        for (BalanceTransformador r : referencia) {
            porClave.put(r.transformerId + "|" + r.mes, r);
        }
        Resultado res = new Resultado();
        Set<String> referenciaCalculada = new HashSet<>();
        for (BalanceTransformador c : calculados) {
            BalanceTransformador r = porClave.get(c.transformerId + "|" + c.mes);
            if (r == null) {
                res.filasSinReferencia++;
                continue;
            }
            referenciaCalculada.add(c.transformerId + "|" + c.mes);
            res.filasComparadas++;
            double d1 = Math.abs(c.energiaInyectadaKwh - r.energiaInyectadaKwh);
            double d2 = Math.abs(c.energiaMedidoresKwh - r.energiaMedidoresKwh);
            double d3 = Math.abs(c.perdidasKwh - r.perdidasKwh);
            double maxFila = Math.max(d1, Math.max(d2, d3));
            res.maximaDiferenciaKwh = Math.max(res.maximaDiferenciaKwh, maxFila);
            if (c.mes >= 1 && c.mes <= 12) {
                res.maximaDiferenciaPorMes[c.mes] = Math.max(res.maximaDiferenciaPorMes[c.mes], maxFila);
            }
            boolean mismaClase = Objects.equals(r.clasificacion, c.clasificacion);
            if (maxFila <= toleranciaKwh + EPSILON && mismaClase) {
                res.filasQueCuadran++;
            } else {
                res.filasQueNoCuadran.add(String.format(Locale.ROOT, "%s,%d,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%s,%s",
                        c.transformerId, c.mes, c.energiaInyectadaKwh, r.energiaInyectadaKwh,
                        c.energiaMedidoresKwh, r.energiaMedidoresKwh, c.perdidasKwh, r.perdidasKwh,
                        c.clasificacion, r.clasificacion));
            }
        }
        res.filasReferenciaSinCalculo = porClave.size() - referenciaCalculada.size();
        return res;
    }
}
