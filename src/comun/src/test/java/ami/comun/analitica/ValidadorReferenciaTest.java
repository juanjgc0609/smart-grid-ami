package ami.comun.analitica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.BalanceTransformador;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class ValidadorReferenciaTest {

    private static BalanceTransformador fila(String transformador, int mes, double inyectada, double medidores) {
        return new BalanceTransformador(transformador, "MT-1", mes, inyectada, medidores, inyectada - medidores,
                0.0, ClasificadorPerdidas.NORMAL, 1, 1, 0);
    }

    @Test
    void laToleranciaEsUnCentesimaDeKwh() {
        List<BalanceTransformador> referencia = List.of(fila("T-1", 1, 100.00, 98.00));

        // 0,01 de diferencia pasa (incluso con el ruido de la coma flotante)
        ValidadorReferencia.Resultado justo = ValidadorReferencia.validar(
                List.of(fila("T-1", 1, 100.01, 98.01)), referencia);
        assertEquals(1, justo.filasComparadas);
        assertEquals(1, justo.filasQueCuadran);
        assertEquals(0, justo.diferencias());

        // 0,02 no pasa
        ValidadorReferencia.Resultado lejos = ValidadorReferencia.validar(
                List.of(fila("T-1", 1, 100.02, 98.00)), referencia);
        assertEquals(0, lejos.filasQueCuadran);
        assertEquals(1, lejos.diferencias());
        assertEquals(1, lejos.filasQueNoCuadran.size());
        assertEquals(0.02, lejos.maximaDiferenciaKwh, 1e-9);
    }

    @Test
    void unaClasificacionDistintaNoCuadraAunqueLosNumerosCoincidan() {
        BalanceTransformador calculada = fila("T-1", 1, 100.00, 98.00);
        calculada.clasificacion = ClasificadorPerdidas.ALTO_RIESGO;
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(
                List.of(calculada), List.of(fila("T-1", 1, 100.00, 98.00)));
        assertEquals(1, v.diferencias());
    }

    @Test
    void conToleranciaConfigurableLaDiferenciaDentroCuadraYFueraNo() {
        List<BalanceTransformador> referencia = List.of(fila("T-1", 1, 100.00, 98.00));

        // 0,8 kWh con tolerancia de 1,0: cuadra (y 1,0 exacto tambien)
        ValidadorReferencia.Resultado dentro = ValidadorReferencia.validar(
                List.of(fila("T-1", 1, 100.80, 98.00)), referencia, 1.0);
        assertEquals(1, dentro.filasQueCuadran);
        ValidadorReferencia.Resultado borde = ValidadorReferencia.validar(
                List.of(fila("T-1", 1, 101.00, 98.00)), referencia, 1.0);
        assertEquals(1, borde.filasQueCuadran);

        // 1,5 kWh con tolerancia de 1,0: no cuadra
        ValidadorReferencia.Resultado fuera = ValidadorReferencia.validar(
                List.of(fila("T-1", 1, 101.50, 98.00)), referencia, 1.0);
        assertEquals(0, fuera.filasQueCuadran);
        assertEquals(1, fuera.diferencias());
    }

    @Test
    void conToleranciaUnaClasificacionDistintaNoCuadraAunqueLaEnergiaCoincida() {
        BalanceTransformador calculada = fila("T-1", 1, 100.00, 98.00);
        calculada.clasificacion = ClasificadorPerdidas.ALTO_RIESGO;
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(
                List.of(calculada), List.of(fila("T-1", 1, 100.00, 98.00)), 1.0);
        assertEquals(1, v.diferencias());
    }

    @Test
    void cuentaLosFaltantesEnLosDosSentidos() {
        List<BalanceTransformador> calculadas = List.of(fila("T-1", 1, 100, 98), fila("T-9", 1, 50, 49));
        List<BalanceTransformador> referencia = List.of(fila("T-1", 1, 100, 98), fila("T-2", 1, 70, 69),
                fila("T-2", 2, 71, 70));
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(calculadas, referencia);
        assertEquals(1, v.filasComparadas);
        assertEquals(1, v.filasSinReferencia);                   // T-9 se calculo pero no esta en la referencia
        assertEquals(2, v.filasReferenciaSinCalculo);            // T-2 meses 1 y 2 nadie los calculo
    }

    /** Escribe una referencia CSV con las filas dadas (transformador, mes, inyectada, medidores). */
    private static Path escribirReferencia(Path carpeta, String... filas) throws java.io.IOException {
        StringBuilder sb = new StringBuilder("mes,nombre_mes,circuit_id,transformer_id,energia_inyectada_kwh,"
                + "energia_registrada_medidores_kwh,perdidas_totales_kwh,porcentaje_perdidas,clasificacion_analitica\n");
        for (String f : filas) {
            String[] c = f.split(",");
            sb.append(c[1]).append(",m,MT-1,").append(c[0]).append(',').append(c[2]).append(',').append(c[3])
                    .append(',').append(Double.parseDouble(c[2]) - Double.parseDouble(c[3])).append(",0,").append(ClasificadorPerdidas.NORMAL).append('\n');
        }
        Path archivo = carpeta.resolve("referencia.csv");
        java.nio.file.Files.writeString(archivo, sb.toString());
        return archivo;
    }

    @Test
    void contarSinCuadrarSumaLosTresTiposDeFila(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        Path ref = escribirReferencia(tmp, "T-1,1,100,98", "T-1,2,100,98", "T-2,1,70,69");
        // todo igual: 0
        assertEquals(0, ValidadorReferencia.contarSinCuadrar(ref,
                List.of(fila("T-1", 1, 100, 98), fila("T-1", 2, 100, 98), fila("T-2", 1, 70, 69)), 1, 12, null, 1.0));
        // una diferencia de energia (5 kWh > 1,0): 1
        assertEquals(1, ValidadorReferencia.contarSinCuadrar(ref,
                List.of(fila("T-1", 1, 105, 98), fila("T-1", 2, 100, 98), fila("T-2", 1, 70, 69)), 1, 12, null, 1.0));
        // falta una fila calculada (la referencia tiene T-2 mes 1): 1
        assertEquals(1, ValidadorReferencia.contarSinCuadrar(ref,
                List.of(fila("T-1", 1, 100, 98), fila("T-1", 2, 100, 98)), 1, 12, null, 1.0));
        // sobra una fila calculada que la referencia no tiene: 1
        assertEquals(1, ValidadorReferencia.contarSinCuadrar(ref,
                List.of(fila("T-1", 1, 100, 98), fila("T-1", 2, 100, 98), fila("T-2", 1, 70, 69), fila("T-9", 1, 5, 5)),
                1, 12, null, 1.0));
        // la referencia se filtra por rango de meses y por transformadores
        assertEquals(0, ValidadorReferencia.contarSinCuadrar(ref, List.of(fila("T-1", 1, 100, 98)), 1, 1, List.of("T-1"), 1.0));
    }

    @Test
    void contarSinCuadrarDevuelveMenosUnoSinArchivoDeReferencia(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        assertEquals(-1, ValidadorReferencia.contarSinCuadrar(tmp.resolve("no-existe.csv"),
                List.of(fila("T-1", 1, 100, 98)), 1, 12, null, 1.0));
    }

    @Test
    void llevaLaMaximaDiferenciaPorMes() {
        List<BalanceTransformador> calculadas = List.of(fila("T-1", 1, 100.005, 98.00), fila("T-1", 2, 100.03, 98.00),
                fila("T-1", 3, 100.00, 98.00));
        List<BalanceTransformador> referencia = List.of(fila("T-1", 1, 100.00, 98.00), fila("T-1", 2, 100.00, 98.00),
                fila("T-1", 3, 100.00, 98.00));
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(calculadas, referencia);
        assertEquals(0.005, v.maximaDiferenciaPorMes[1], 1e-9);
        assertEquals(0.03, v.maximaDiferenciaPorMes[2], 1e-9);
        assertEquals(0.0, v.maximaDiferenciaPorMes[3], 1e-9);
        assertEquals(0.03, v.maximaDiferenciaKwh, 1e-9);
        assertTrue(v.maximaDiferenciaPorMes[4] == 0.0);
    }
}
