package ami.comun.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Segmento;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ConstructorIndice, IndiceTelemetria y LectorSegmento con archivos pequenos hechos a mano:
 * sin salto final, sin cabecera, con BOM, indice truncado o de otro CSV, archivo mas corto que el indice.
 */
class IndiceCompletoTest {

    private static final String CABECERA =
            "meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n";
    // 4 filas: SM-1 (enero y febrero) y MACRO-T-1 (enero y febrero)
    private static final String FILAS =
            "SM-1,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n"
            + "SM-1,T-1,2025-02-01 00:00:00,120.0,1.0,10.01,NORMAL\n"
            + "MACRO-T-1,T-1,2025-01-31 23:59:30,120.0,2.0,20.00,NORMAL\n"
            + "MACRO-T-1,T-1,2025-02-01 00:00:00,120.0,2.0,20.02,VOLTAGE_SAG";   // sin salto final a proposito

    private static Path escribir(Path dir, String nombre, String contenido) throws IOException {
        Path archivo = dir.resolve(nombre);
        Files.write(archivo, contenido.getBytes(StandardCharsets.UTF_8));
        return archivo;
    }

    private static List<String> lineasDelIndice(Path carpetaIndice) throws IOException {
        return Files.readAllLines(carpetaIndice.resolve(ArchivosDataset.INDICE), StandardCharsets.UTF_8);
    }

    private static void escribirLineas(Path carpetaIndice, List<String> lineas) throws IOException {
        Files.write(carpetaIndice.resolve(ArchivosDataset.INDICE),
                (String.join("\n", lineas) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String primeraLinea(Path csv, Segmento s) throws IOException {
        ParserLinea p = new ParserLinea();
        try (FileChannel canal = FileChannel.open(csv, StandardOpenOption.READ)) {
            LectorSegmento lector = new LectorSegmento(canal, s.offsetInicio, s.offsetFin);
            assertTrue(lector.siguiente(p));
            return p.meterId() + "/" + p.codigoEvento();
        }
    }

    @Test
    void archivoSinSaltoDeLineaFinalSeIndexaCompleto(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + FILAS);
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        assertEquals(4, indice.filasTotales());
        Segmento ultimo = indice.segmento("MACRO-T-1", 2);
        assertNotNull(ultimo);
        assertEquals(Files.size(csv), ultimo.offsetFin);          // llega hasta el ultimo byte
        assertEquals("MACRO-T-1/VOLTAGE_SAG", primeraLinea(csv, ultimo));
    }

    @Test
    void archivoSinCabeceraNoPierdeLaPrimeraFila(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", FILAS + "\n");
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        assertEquals(4, indice.filasTotales());
        assertEquals(0L, indice.segmento("SM-1", 1).offsetInicio);
        assertEquals(1, indice.filas("SM-1", 1));
    }

    @Test
    void marcaBomAlInicioSeTolera(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", "﻿" + CABECERA + FILAS + "\n");
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        assertEquals(4, indice.filasTotales());
        assertEquals("SM-1/NORMAL", primeraLinea(csv, indice.segmento("SM-1", 1)));
    }

    @Test
    void marcaBomEnUnArchivoSinCabeceraTambienSeTolera(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", "﻿" + FILAS + "\n");
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        assertEquals(4, indice.filasTotales());
        assertEquals("SM-1/NORMAL", primeraLinea(csv, indice.segmento("SM-1", 1)));
    }

    @Test
    void elIndiceTerminaConLaMarcaConFilasYTamano(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + FILAS);
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        List<String> lineas = lineasDelIndice(tmp.resolve("idx"));
        assertEquals("#FIN,4," + Files.size(csv), lineas.get(lineas.size() - 1));
        assertFalse(Files.exists(tmp.resolve("idx").resolve(ArchivosDataset.INDICE + ".tmp")),
                "el temporal se renombra al terminar");
    }

    @Test
    void indiceSinLaMarcaFinalNoSeCarga(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + FILAS);
        Path idx = tmp.resolve("idx");
        new ConstructorIndice(csv, idx).construir();
        List<String> lineas = lineasDelIndice(idx);

        // se quita la ultima linea (la marca): construccion interrumpida
        escribirLineas(idx, lineas.subList(0, lineas.size() - 1));
        IOException e = assertThrows(IOException.class, () -> IndiceTelemetria.cargar(idx));
        assertTrue(e.getMessage().contains("incompleto"), e.getMessage());

        // se quitan tambien filas de segmentos: igualmente incompleto
        escribirLineas(idx, lineas.subList(0, 2));
        assertThrows(IOException.class, () -> IndiceTelemetria.cargar(idx));
    }

    @Test
    void indiceConUnSegmentoMenosPeroConMarcaEstaCorrupto(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + FILAS);
        Path idx = tmp.resolve("idx");
        new ConstructorIndice(csv, idx).construir();
        List<String> lineas = lineasDelIndice(idx);
        // se quita una fila de segmento pero se deja la marca: las filas ya no suman
        lineas.remove(1);
        escribirLineas(idx, lineas);
        IOException e = assertThrows(IOException.class, () -> IndiceTelemetria.cargar(idx));
        assertTrue(e.getMessage().contains("corrupto"), e.getMessage());
    }

    @Test
    void indiceDeOtroCsvSeDetectaPorElTamano(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + FILAS);
        Path idx = tmp.resolve("idx");
        new ConstructorIndice(csv, idx).construir();
        IndiceTelemetria.cargar(idx, csv);                       // el mismo archivo: pasa

        Path otro = escribir(tmp, "otro.csv", CABECERA + FILAS + "\nSM-2,T-1,2025-02-01 00:00:30,120.0,1.0,5.00,NORMAL\n");
        IOException e = assertThrows(IOException.class, () -> IndiceTelemetria.cargar(idx, otro));
        assertTrue(e.getMessage().contains("otro archivo"), e.getMessage());
    }

    @Test
    void lineaInvalidaDetieneLaConstruccionConElNumeroDeLinea(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + "SM-1,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\nbasura\n");
        Path idx = tmp.resolve("idx");
        IOException e = assertThrows(IOException.class, () -> new ConstructorIndice(csv, idx).construir());
        assertTrue(e.getMessage().contains("linea 3"), e.getMessage());
        // no quedo un indice que parezca valido
        assertFalse(Files.exists(idx.resolve(ArchivosDataset.INDICE)));
    }

    @Test
    void archivoMasCortoQueElIndiceFallaAlLeer(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "corto.csv", "SM-1,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n");
        ParserLinea p = new ParserLinea();
        try (FileChannel canal = FileChannel.open(csv, StandardOpenOption.READ)) {
            LectorSegmento lector = new LectorSegmento(canal, 0, 100_000);     // el indice prometia mucho mas
            assertTrue(lector.siguiente(p));
            IOException e = assertThrows(IOException.class, () -> lector.siguiente(p));
            assertTrue(e.getMessage().contains("indice"), e.getMessage());
        }
    }

    // mismo contenido que FILAS pero en el orden real: mes primero, luego dispositivo
    private static final String FILAS_MES_PRIMERO =
            "SM-1,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n"
            + "MACRO-T-1,T-1,2025-01-31 23:59:30,120.0,2.0,20.00,NORMAL\n"
            + "SM-1,T-1,2025-02-01 00:00:00,120.0,1.0,10.01,NORMAL\n"
            + "MACRO-T-1,T-1,2025-02-01 00:00:00,120.0,2.0,20.02,VOLTAGE_SAG\n";

    @Test
    void filasEntrelazadasEnOrdenMesPrimeroSeIndexanSinAnomalias(@TempDir Path tmp) throws Exception {
        Path csv = escribir(tmp, "t.csv", CABECERA + FILAS_MES_PRIMERO);
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        assertEquals(4, indice.filasTotales());
        assertEquals(1, indice.filas("SM-1", 1));
        assertEquals(1, indice.filas("SM-1", 2));
        List<Segmento> sm = indice.segmentos("SM-1", 1, 2);
        assertEquals(2, sm.size());
        assertTrue(sm.get(0).offsetFin < sm.get(1).offsetInicio, "hay filas de otro dispositivo entre los dos meses");
        assertEquals("SM-1/NORMAL", primeraLinea(csv, sm.get(1)));
        assertEquals("MACRO-T-1/VOLTAGE_SAG", primeraLinea(csv, indice.segmento("MACRO-T-1", 2)));
        String resumen = Files.readString(tmp.resolve("idx").resolve(ArchivosDataset.INDICE_RESUMEN));
        assertTrue(resumen.contains("violaciones_timestamp_no_creciente: 0"), resumen);
        assertTrue(resumen.contains("violaciones_energia_decreciente: 0"), resumen);
    }

    @Test
    void laMonotoniaSeVerificaTambienEntreBloquesDelMismoDispositivo(@TempDir Path tmp) throws Exception {
        // la energia de SM-1 baja de enero (10.00) a febrero (9.00)
        String filas = "SM-1,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n"
                + "SM-2,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n"
                + "SM-1,T-1,2025-02-01 00:00:00,120.0,1.0,9.00,NORMAL\n";
        Path csv = escribir(tmp, "t.csv", CABECERA + filas);
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        String resumen = Files.readString(tmp.resolve("idx").resolve(ArchivosDataset.INDICE_RESUMEN));
        assertTrue(resumen.contains("violaciones_energia_decreciente: 1"), resumen);
    }

    @Test
    void elMismoDispositivoYMesRepetidoSeRechaza(@TempDir Path tmp) throws Exception {
        String filas = "SM-1,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n"
                + "SM-2,T-1,2025-01-31 23:59:30,120.0,1.0,10.00,NORMAL\n"
                + "SM-1,T-1,2025-01-31 23:59:45,120.0,1.0,10.01,NORMAL\n";      // SM-1 enero por segunda vez
        Path csv = escribir(tmp, "t.csv", CABECERA + filas);
        Path idx = tmp.resolve("idx");
        IOException e = assertThrows(IOException.class, () -> new ConstructorIndice(csv, idx).construir());
        assertTrue(e.getMessage().contains("SM-1") && e.getMessage().contains("linea 4"), e.getMessage());
        assertFalse(Files.exists(idx.resolve(ArchivosDataset.INDICE)));
    }
}
