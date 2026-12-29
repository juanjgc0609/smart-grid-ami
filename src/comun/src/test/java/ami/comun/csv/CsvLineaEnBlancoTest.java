package ami.comun.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;

import SmartGrid.BalanceTransformador;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La cabecera es la primera linea NO en blanco: lineas vacias al inicio no hacen leer la cabecera como dato. */
class CsvLineaEnBlancoTest {

    private static final String CABECERA = "mes,nombre_mes,circuit_id,transformer_id,energia_inyectada_kwh,"
            + "energia_registrada_medidores_kwh,perdidas_totales_kwh,porcentaje_perdidas,clasificacion_analitica";
    private static final String FILA = "1,January,MT-01,T-101,100.0,98.0,2.0,2.0,NORMAL (x)";

    private static List<BalanceTransformador> leer(Path dir, String contenido) throws Exception {
        Path archivo = dir.resolve("ref.csv");
        Files.write(archivo, contenido.getBytes(StandardCharsets.UTF_8));
        return LectorReferenciaCsv.leer(archivo);
    }

    @Test
    void primeraLineaEnBlancoAntesDeLaCabecera(@TempDir Path tmp) throws Exception {
        List<BalanceTransformador> filas = leer(tmp, "\n\n" + CABECERA + "\n" + FILA + "\n");
        assertEquals(1, filas.size());
        assertEquals(1, filas.get(0).mes);
        assertEquals("T-101", filas.get(0).transformerId);
    }

    @Test
    void bomYLineaEnBlancoDespuesDeLaCabecera(@TempDir Path tmp) throws Exception {
        List<BalanceTransformador> filas = leer(tmp, "﻿" + CABECERA + "\n\n" + FILA + "\n\n");
        assertEquals(1, filas.size());
    }

    @Test
    void sinLineasEnBlancoSigueIgual(@TempDir Path tmp) throws Exception {
        assertEquals(1, leer(tmp, CABECERA + "\n" + FILA).size());
    }
}
