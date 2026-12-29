package ami.comun.analitica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.BalanceTransformador;
import SmartGrid.ResultadoAnalitica;
import ami.comun.csv.LectorReferenciaCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.ConstructorIndice;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.muestra.GeneradorMuestra;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Analitica completa sobre la muestra sintetica, contra la referencia que calculo el generador. */
class AnaliticaMuestraTest {

    private GeneradorMuestra.Resultado generar(Path tmp, MetodoEnergia metodo) throws Exception {
        GeneradorMuestra.Parametros p = new GeneradorMuestra.Parametros();
        p.metodoEnergia = metodo;
        GeneradorMuestra.Resultado r = GeneradorMuestra.generar(tmp.resolve("datos"), p);
        new ConstructorIndice(r.carpeta.resolve(ArchivosDataset.TELEMETRIA), tmp.resolve("indice")).construir();
        return r;
    }

    @ParameterizedTest
    @EnumSource(MetodoEnergia.class)
    void balanceCoincideConLaReferenciaDelGenerador(MetodoEnergia metodo, @TempDir Path tmp) throws Exception {
        GeneradorMuestra.Resultado muestra = generar(tmp, metodo);
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("indice"));

        ResultadoAnalitica res = EjecutorSecuencial.ejecutar(muestra.carpeta, indice,
                new ConfigAnalitica(10.0, 2, metodo), 1, 12, null, "prueba");

        List<BalanceTransformador> referencia =
                LectorReferenciaCsv.leer(muestra.carpeta.resolve(ArchivosDataset.REFERENCIA));
        assertEquals(8, referencia.size());                        // 4 transformadores x 2 meses
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(Arrays.asList(res.porTransformador), referencia);
        assertEquals(8, v.filasComparadas);
        assertEquals(0, v.diferencias(), String.join("\n", v.filasQueNoCuadran));
        assertEquals(0, v.filasSinReferencia);
        assertTrue(v.maximaDiferenciaKwh <= 0.01 + 1e-9);

        // la referencia leida del CSV es la misma que el generador tenia en memoria
        assertEquals(muestra.referencia.size(), referencia.size());

        // clasificacion: solo el transformador fraudulento es ALTO RIESGO
        for (BalanceTransformador b : res.porTransformador) {
            if (b.transformerId.equals(muestra.transformadorFraudulento)) {
                assertTrue(b.clasificacion.startsWith("ALTO RIESGO"), b.transformerId + " mes " + b.mes);
            } else {
                assertTrue(b.clasificacion.startsWith("NORMAL"), b.transformerId + " mes " + b.mes);
            }
            assertEquals(8, b.medidoresConDatos);
        }
        // con K = 2 meses consecutivos el fraudulento es critico (la muestra abarca enero y febrero)
        assertEquals(Arrays.asList(muestra.transformadorFraudulento), Arrays.asList(res.transformadoresCriticos));
        assertEquals(4, res.porCircuito.length);                   // 2 circuitos x 2 meses
    }

    @ParameterizedTest
    @EnumSource(MetodoEnergia.class)
    void soloFebreroUsaElMesAnteriorComoBase(MetodoEnergia metodo, @TempDir Path tmp) throws Exception {
        GeneradorMuestra.Resultado muestra = generar(tmp, metodo);
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("indice"));

        ResultadoAnalitica res = EjecutorSecuencial.ejecutar(muestra.carpeta, indice,
                ConfigAnalitica.porDefecto(metodo), 2, 2, null, "prueba-feb");

        List<BalanceTransformador> referencia =
                LectorReferenciaCsv.leer(muestra.carpeta.resolve(ArchivosDataset.REFERENCIA));
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(Arrays.asList(res.porTransformador), referencia);
        assertEquals(4, v.filasComparadas);                       // 4 transformadores, solo febrero
        assertEquals(0, v.diferencias(), String.join("\n", v.filasQueNoCuadran));
    }

    @org.junit.jupiter.api.Test
    void unSoloTransformadorSeProcesaSolo(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.Resultado muestra = generar(tmp, MetodoEnergia.ULTIMA_MENOS_PRIMERA);
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("indice"));
        ResultadoAnalitica res = EjecutorSecuencial.ejecutar(muestra.carpeta, indice,
                ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA), 1, 12,
                Arrays.asList("T-101"), "prueba-uno");
        assertEquals(2, res.porTransformador.length);             // enero y febrero
        assertEquals("T-101", res.porTransformador[0].transformerId);
    }
}
