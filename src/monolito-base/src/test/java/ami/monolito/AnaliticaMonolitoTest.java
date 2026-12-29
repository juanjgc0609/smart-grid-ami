package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Credencial;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ResultadoAnalitica;
import ami.comun.analitica.ConfigAnalitica;
import ami.comun.analitica.EjecutorSecuencial;
import ami.comun.analitica.MetodoEnergia;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dataset.ArchivosDataset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La analitica del monolito (por ICE) da lo mismo que EjecutorSecuencial llamado directo. */
class AnaliticaMonolitoTest {

    @Test
    void elResultadoPorICEIgualaAlEjecutorSecuencialDirecto(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial analista = m.credencial("analista01");
            ResultadoAnalitica porIce = m.analitica().ejecutarBalanceAnual(analista,
                    new ParametrosAnalitica(1, 12, new String[0], 1));

            IndiceTelemetria indice = IndiceTelemetria.cargar(m.carpetaIndice);
            ResultadoAnalitica directo = EjecutorSecuencial.ejecutar(m.muestra.carpeta, indice,
                    new ConfigAnalitica(ConfigAnalitica.UMBRAL_POR_DEFECTO, ConfigAnalitica.MESES_CRITICO_POR_DEFECTO,
                            MetodoEnergia.ULTIMA_MENOS_PRIMERA), 1, 12, null, "directo");

            assertEquals(8, porIce.porTransformador.length);       // 4 transformadores x 2 meses de la muestra
            assertArrayEquals(directo.porTransformador, porIce.porTransformador);
            assertArrayEquals(directo.porCircuito, porIce.porCircuito);
            assertArrayEquals(directo.transformadoresCriticos, porIce.transformadoresCriticos);
            assertArrayEquals(directo.circuitosCriticos, porIce.circuitosCriticos);
            assertEquals("secuencial", porIce.implementacion);
            assertEquals(1, porIce.trabajadores);

            // el resultado quedo guardado y se puede consultar por corrida y mes
            assertEquals(8, m.analitica().consultarBalance(analista, porIce.idCorrida, 0).length);
            assertTrue(m.analitica().consultarBalance(analista, porIce.idCorrida, 1).length > 0);
        }
    }

    @Test
    void elMonolitoValidaContraLaReferencia(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial analista = m.credencial("analista01");
            ParametrosAnalitica todo = new ParametrosAnalitica(1, 12, new String[0], 1);

            // la muestra trae su referencia con el mismo metodo: todo cuadra (0), no es -1 (sin referencia)
            ResultadoAnalitica ok = m.analitica().ejecutarBalanceAnual(analista, todo);
            assertEquals(0, ok.filasSinCuadrar);
            assertTrue(ok.parametros.contains("toleranciaKwh 1.0"));

            // si a la referencia le falta una fila, esa fila calculada queda sin referencia: ya no es 0
            Path referencia = m.muestra.carpeta.resolve(ArchivosDataset.REFERENCIA);
            List<String> lineas = new ArrayList<>(Files.readAllLines(referencia));
            lineas.remove(lineas.size() - 1);
            Files.write(referencia, lineas);
            ResultadoAnalitica conFalta = m.analitica().ejecutarBalanceAnual(analista, todo);
            assertEquals(1, conFalta.filasSinCuadrar);

            // sin archivo de referencia: -1
            Files.delete(referencia);
            ResultadoAnalitica sinReferencia = m.analitica().ejecutarBalanceAnual(analista, todo);
            assertEquals(-1, sinReferencia.filasSinCuadrar);
        }
    }

    @Test
    void unaReferenciaMalFormadaNoPierdeLaAnaliticaYDejaMenosUno(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial analista = m.credencial("analista01");
            Path referencia = m.muestra.carpeta.resolve(ArchivosDataset.REFERENCIA);
            Files.writeString(referencia, "cabecera\nesto,no,es,una,referencia\n");
            ResultadoAnalitica r = m.analitica().ejecutarBalanceAnual(analista,
                    new ParametrosAnalitica(1, 12, new String[0], 1));
            assertEquals(-1, r.filasSinCuadrar);                                       // no se pudo validar
            assertEquals(8, r.porTransformador.length);                                // pero la analitica llego
            assertEquals(8, m.analitica().consultarBalance(analista, r.idCorrida, 0).length);   // y quedo guardada
        }
    }

    @Test
    void unRangoDeMesesInvalidoDevuelveErrorAmi(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial analista = m.credencial("analista01");
            org.junit.jupiter.api.Assertions.assertThrows(SmartGrid.ErrorAmi.class, () ->
                    m.analitica().ejecutarBalanceAnual(analista, new ParametrosAnalitica(5, 2, new String[0], 1)));
        }
    }
}
