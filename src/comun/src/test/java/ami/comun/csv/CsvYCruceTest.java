package ami.comun.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.BalanceTransformador;
import SmartGrid.ReporteCampo;
import ami.comun.analitica.CruceCuadrillas;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.util.Tiempo;
import ami.comun.dominio.MapaTopologia;
import ami.comun.muestra.GeneradorMuestra;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CsvYCruceTest {

    @Test
    void normalizadorCorrigeSoloLosMalFormados() {
        assertEquals("MACRO-T-101", NormalizadorIds.macro("MACRO-T101"));
        assertEquals("MACRO-T-101", NormalizadorIds.macro("MACRO-T-101"));
        assertEquals("SM-0001", NormalizadorIds.macro("SM-0001"));
        assertEquals("T-101", NormalizadorIds.transformador("T101"));
    }

    @Test
    void lectoresYMapaSobreLaMuestra(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.generar(tmp, new GeneradorMuestra.Parametros());
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(tmp));
        assertEquals(Arrays.asList("T-101", "T-102", "T-201", "T-202"), mapa.transformadores());
        assertEquals(2, mapa.zonas().size());
        assertTrue(mapa.zonas().get(0).contains("Mónica"));       // UTF-8 bien leido
        assertEquals("MT-01", mapa.circuitoDe("T-102"));
        assertEquals(mapa.zonas().get(1), mapa.zonaDe("T-201"));
        assertEquals("MACRO-T-101", mapa.macroDe("T-101"));
        assertEquals(8, mapa.medidoresDe("T-101").size());
        assertEquals("SM-0001", mapa.medidoresDe("T-101").get(0));
        assertEquals("T-102", mapa.transformadorDeDispositivo("SM-0009"));

        List<BalanceTransformador> ref = LectorReferenciaCsv.leer(tmp.resolve(ArchivosDataset.REFERENCIA));
        assertEquals(8, ref.size());
        assertTrue(ref.get(0).clasificacion.startsWith("NORMAL"));

        List<ReporteCampo> reportes = LectorCuadrillasCsv.leer(tmp.resolve(ArchivosDataset.CUADRILLAS));
        assertEquals(3, reportes.size());
        assertEquals("MACRO-T-101", reportes.get(1).meterId);            // MACRO-T101 ya normalizado
        assertEquals(Tiempo.epochMs("2025-01-31 09:30:00"), reportes.get(0).fechaHora);
        assertEquals(0L, reportes.get(0).tsEmision);
    }

    @Test
    void filaConColumnasDeMenosFallaConMensajeClaro(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.generar(tmp, new GeneradorMuestra.Parametros());
        Files.writeString(tmp.resolve(ArchivosDataset.CIRCUITOS),
                "circuit_id,nombre,subestacion_id,zona,tension_nominal_kv\nMT-01,Circuito,SUB,Zona,Otra,13.2\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LectorTopologiaCsv.leer(tmp));
        assertTrue(e.getMessage().contains("circuitos.csv"));
        assertTrue(e.getMessage().contains("linea 2"));
        assertTrue(e.getMessage().contains("5 columnas"));
    }

    @Test
    void elIdMalFormadoSeCruzaBien(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.generar(tmp, new GeneradorMuestra.Parametros());
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(tmp));

        // reporte sin transformador y con el macromedidor mal escrito
        ReporteCampo r = new ReporteCampo("X", Tiempo.epochMs("2025-02-01 10:00:00"), "CUAD", "",
                "MACRO-T101", "x", "Alta", "PENDIENTE", 0L);
        assertEquals("T-101", CruceCuadrillas.resolverTransformador(r, mapa));

        // con los reportes de la muestra: T-101 tiene 1 en enero y 1 en febrero; T-102 (fraude) 1 en enero
        List<BalanceTransformador> balances = new ArrayList<>(LectorReferenciaCsv.leer(
                tmp.resolve(ArchivosDataset.REFERENCIA)));
        int sinResolver = CruceCuadrillas.asignar(balances, LectorCuadrillasCsv.leer(
                tmp.resolve(ArchivosDataset.CUADRILLAS)), mapa);
        assertEquals(0, sinResolver);
        for (BalanceTransformador b : balances) {
            int esperado = 0;
            if (b.transformerId.equals("T-101")) {
                esperado = 1;                                           // enero: REP-1; febrero: REP-2
            } else if (b.transformerId.equals("T-102") && b.mes == 1) {
                esperado = 1;
            }
            assertEquals(esperado, b.eventosCampo, b.transformerId + " mes " + b.mes);
        }
    }
}
