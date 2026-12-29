package ami.comun.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import SmartGrid.Segmento;
import ami.comun.muestra.GeneradorMuestra;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DatasetTest {

    @Test
    void parserConvierteLineaRealYTimestampAUtc() {
        ParserLinea p = new ParserLinea();
        p.parsear("SM-0001,T-101,2025-01-01 00:00:30,119.6,0.863,4411.13,NORMAL");
        Lectura l = p.aLectura();
        assertEquals("SM-0001", l.meterId);
        assertEquals("T-101", l.transformerId);
        assertEquals(1735689630000L, l.tsMedicion);                    // 2025-01-01T00:00:30Z
        assertEquals(LocalDateTime.of(2025, 1, 1, 0, 0, 30).toInstant(ZoneOffset.UTC).toEpochMilli(), l.tsMedicion);
        assertEquals(119.6, l.voltajeRms);
        assertEquals(0.863, l.potenciaActivaKw);
        assertEquals(4411.13, l.energiaAcumuladaKwh);
        assertEquals("NORMAL", l.codigoEvento);
        assertEquals(0L, l.tsEmision);
        assertEquals(1, p.mes());

        p.parsear("MACRO-T-420,T-420,2025-12-31 23:59:30,118.7,19.263,396986.66,VOLTAGE_SAG");
        assertEquals(1767225570000L, p.tsMs());                        // 2025-12-31T23:59:30Z
        assertEquals(12, p.mes());
        assertEquals(396986.66, p.energiaAcumuladaKwh());
        assertEquals("VOLTAGE_SAG", p.codigoEvento());
    }

    @Test
    void parserRechazaLineaConColumnasDeMas() {
        ParserLinea p = new ParserLinea();
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> p.parsear("SM-0001,T-101,2025-01-01 00:00:30,119.6,0.863,4411.13,NORMAL,extra"));
        assertTrue(e.getMessage().contains("SM-0001"));
    }

    @Test
    void indiceYSegmentosConFinDeLineaLf(@TempDir Path tmp) throws Exception {
        Path datos = tmp.resolve("datos");
        GeneradorMuestra.generar(datos, new GeneradorMuestra.Parametros());
        verificarIndice(datos.resolve(ArchivosDataset.TELEMETRIA), tmp.resolve("indiceLf"));
    }

    @Test
    void indiceYSegmentosConFinDeLineaCrlf(@TempDir Path tmp) throws Exception {
        Path datos = tmp.resolve("datos");
        GeneradorMuestra.generar(datos, new GeneradorMuestra.Parametros());
        String texto = Files.readString(datos.resolve(ArchivosDataset.TELEMETRIA), StandardCharsets.UTF_8);
        Path crlf = tmp.resolve("telemetria_crlf.csv");
        Files.writeString(crlf, texto.replace("\n", "\r\n"), StandardCharsets.UTF_8);
        verificarIndice(crlf, tmp.resolve("indiceCrlf"));
    }

    /** Construye el indice y comprueba, para cada (dispositivo, mes), que el segmento trae exactamente sus filas. */
    private void verificarIndice(Path csv, Path carpetaIndice) throws IOException {
        new ConstructorIndice(csv, carpetaIndice).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(carpetaIndice);

        // esperado: leer el archivo con Files y agrupar por (dispositivo, mes)
        List<String> lineas = Files.readAllLines(csv, StandardCharsets.UTF_8);   // acepta LF y CRLF
        Map<String, List<String>> esperado = new LinkedHashMap<>();
        ParserLinea p = new ParserLinea();
        for (int i = 1; i < lineas.size(); i++) {
            p.parsear(lineas.get(i));
            esperado.computeIfAbsent(p.meterId() + "|" + p.mes(), k -> new ArrayList<>()).add(lineas.get(i));
        }
        assertEquals(lineas.size() - 1, indice.filasTotales());

        try (FileChannel canal = FileChannel.open(csv, StandardOpenOption.READ)) {
            long suma = 0;
            for (Map.Entry<String, List<String>> e : esperado.entrySet()) {
                String[] clave = e.getKey().split("\\|");
                String dispositivo = clave[0];
                int mes = Integer.parseInt(clave[1]);
                Segmento s = indice.segmento(dispositivo, mes);
                assertNotNull(s, e.getKey());
                assertEquals(e.getValue().size(), indice.filas(dispositivo, mes));
                suma += indice.filas(dispositivo, mes);

                LectorSegmento lector = new LectorSegmento(canal, s.offsetInicio, s.offsetFin);
                int n = 0;
                while (lector.siguiente(p)) {
                    assertEquals(dispositivo, p.meterId());
                    assertEquals(mes, p.mes());
                    n++;
                }
                assertEquals(e.getValue().size(), n, e.getKey());
            }
            assertEquals(indice.filasTotales(), suma);

            // la primera y la ultima fila de un segmento coinciden con el archivo
            String clave = esperado.keySet().iterator().next();
            String[] c = clave.split("\\|");
            List<String> filas = esperado.get(clave);
            Segmento s = indice.segmento(c[0], Integer.parseInt(c[1]));
            LectorSegmento lector = new LectorSegmento(canal, s.offsetInicio, s.offsetFin);
            assertTrue(lector.siguiente(p));
            ParserLinea referencia = new ParserLinea();
            referencia.parsear(filas.get(0));
            assertEquals(referencia.tsMs(), p.tsMs());
            assertEquals(referencia.energiaAcumuladaKwh(), p.energiaAcumuladaKwh());
        }

        String resumen = Files.readString(carpetaIndice.resolve(ArchivosDataset.INDICE_RESUMEN));
        assertTrue(resumen.contains("violaciones_timestamp_no_creciente: 0"));
        assertTrue(resumen.contains("violaciones_energia_decreciente: 0"));
        assertTrue(resumen.contains("NORMAL"));
        assertFalse(resumen.contains("parcial"));
    }

    @Test
    void segmentosDeVariosMesesSonUnoPorMesYSoloTraenSuDispositivo(@TempDir Path tmp) throws Exception {
        Path datos = tmp.resolve("datos");
        GeneradorMuestra.generar(datos, new GeneradorMuestra.Parametros());      // 31 ene - 1 feb, orden mes-primero
        Path csv = datos.resolve(ArchivosDataset.TELEMETRIA);
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));

        List<Segmento> lista = indice.segmentos("SM-0001", 1, 2);
        assertEquals(2, lista.size());
        assertEquals(indice.segmento("SM-0001", 1).offsetInicio, lista.get(0).offsetInicio);
        assertEquals(indice.segmento("SM-0001", 2).offsetInicio, lista.get(1).offsetInicio);
        // en el archivo real NO son contiguos: entre enero y febrero hay filas de otros dispositivos
        assertTrue(lista.get(0).offsetFin < lista.get(1).offsetInicio);
        assertEquals(1, indice.segmentos("SM-0001", 2, 2).size());
        assertTrue(indice.segmentos("SM-0001", 3, 12).isEmpty());
        assertTrue(indice.segmentos("NO-EXISTE", 1, 12).isEmpty());

        ParserLinea p = new ParserLinea();
        try (FileChannel canal = FileChannel.open(csv, StandardOpenOption.READ)) {
            for (int i = 0; i < lista.size(); i++) {
                Segmento s = lista.get(i);
                LectorSegmento lector = new LectorSegmento(canal, s.offsetInicio, s.offsetFin);
                long n = 0;
                while (lector.siguiente(p)) {
                    assertEquals("SM-0001", p.meterId());
                    assertEquals(i + 1, p.mes());
                    n++;
                }
                assertEquals(indice.filas("SM-0001", i + 1), n);
            }
        }
        assertEquals(2880 * 2L, indice.filas("SM-0001", 1) + indice.filas("SM-0001", 2));
    }

    @Test
    void laMuestraSigueElOrdenRealMesTransformadorTiempo(@TempDir Path tmp) throws Exception {
        Path datos = tmp.resolve("datos");
        GeneradorMuestra.generar(datos, new GeneradorMuestra.Parametros());
        List<String> lineas = Files.readAllLines(datos.resolve(ArchivosDataset.TELEMETRIA), StandardCharsets.UTF_8);
        ParserLinea p = new ParserLinea();
        p.parsear(lineas.get(1));
        assertEquals("SM-0001", p.meterId());
        assertEquals(1, p.mes());
        // el primer bloque de enero son 2880 lecturas del dia 31 por dispositivo (1 dia de enero); el 9o dispositivo
        // del mes es el macromedidor del primer transformador
        p.parsear(lineas.get(1 + 8 * 2880));
        assertEquals("MACRO-T-101", p.meterId());
        p.parsear(lineas.get(1 + 9 * 2880));
        assertEquals("SM-0009", p.meterId());
        // febrero empieza de nuevo por SM-0001
        p.parsear(lineas.get(1 + 36 * 2880));
        assertEquals("SM-0001", p.meterId());
        assertEquals(2, p.mes());
    }
}
