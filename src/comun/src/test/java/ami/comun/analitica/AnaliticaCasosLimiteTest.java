package ami.comun.analitica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.BalanceTransformador;
import SmartGrid.Circuito;
import SmartGrid.Medidor;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.TareaBalance;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.csv.LectorReferenciaCsv;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.ConstructorIndice;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import ami.comun.muestra.GeneradorMuestra;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Casos limite de la analitica: medidor sin datos, macromedidor ausente, inyectada = 0, redondeo,
 * rango de meses, medidoresEsperados y una muestra que cruza noviembre y diciembre.
 */
class AnaliticaCasosLimiteTest {

    private static final String CABECERA =
            "meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n";

    /** Topologia en memoria: T-1 con macromedidor MACRO-T-1 y dos medidores, SM-1 y SM-2. */
    private static MapaTopologia mapaMinimo() {
        return new MapaTopologia(new Topologia(
                new Circuito[] {new Circuito("MT-1", "Circuito 1", "SUB-1", "Zona A", 13.2)},
                new Transformador[] {new Transformador("T-1", "MT-1", "MACRO-T-1", 75, 0, 0, "b")},
                new Medidor[] {new Medidor("SM-1", "T-1", "Residencial", 0, 0, 2),
                    new Medidor("SM-2", "T-1", "Comercial", 0, 0, 3)}));
    }

    private static String fila(String id, String ts, String energia) {
        return id + ",T-1," + ts + ",120.0,1.0," + energia + ",NORMAL\n";
    }

    /** Escribe una telemetria diminuta, le construye el indice y corre la analitica secuencial de enero. */
    private static ResultadoAnalitica correr(Path tmp, MetodoEnergia metodo, String... filas) throws Exception {
        Path csv = tmp.resolve("t.csv");
        Files.write(csv, (CABECERA + String.join("", filas)).getBytes(StandardCharsets.UTF_8));
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        return EjecutorSecuencial.ejecutar(csv, mapaMinimo(), indice, null, ConfigAnalitica.porDefecto(metodo),
                1, 12, null, "prueba");
    }

    @Test
    void medidorSinDatosSeVeEnMedidoresConDatosMenorQueEsperados(@TempDir Path tmp) throws Exception {
        // SM-2 existe en la topologia pero no tiene ninguna lectura
        ResultadoAnalitica r = correr(tmp, MetodoEnergia.ULTIMA_MENOS_PRIMERA,
                fila("SM-1", "2025-01-01 00:00:30", "10.00"), fila("SM-1", "2025-01-01 00:01:00", "12.00"),
                fila("MACRO-T-1", "2025-01-01 00:00:30", "20.00"), fila("MACRO-T-1", "2025-01-01 00:01:00", "25.00"));
        assertEquals(1, r.porTransformador.length);
        BalanceTransformador b = r.porTransformador[0];
        assertEquals(1, b.medidoresConDatos);
        assertEquals(2, b.medidoresEsperados);                   // sale de la topologia, no de los segmentos
        assertEquals(5.00, b.energiaInyectadaKwh, 1e-9);
        assertEquals(2.00, b.energiaMedidoresKwh, 1e-9);
        assertEquals(3.00, b.perdidasKwh, 1e-9);
        assertEquals(60.0, b.porcentajePerdidas, 1e-9);
        assertTrue(b.clasificacion.startsWith("ALTO RIESGO"));
    }

    @Test
    void macromedidorAusenteFallaConMensajeClaro(@TempDir Path tmp) {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> correr(tmp, MetodoEnergia.ULTIMA_MENOS_PRIMERA,
                        fila("SM-1", "2025-01-01 00:00:30", "10.00"), fila("SM-1", "2025-01-01 00:01:00", "12.00")));
        assertTrue(e.getMessage().contains("MACRO-T-1"), e.getMessage());
        assertTrue(e.getMessage().contains("T-1"), e.getMessage());
    }

    @Test
    void inyectadaCeroNoSeClasificaComoNormal(@TempDir Path tmp) throws Exception {
        ResultadoAnalitica r = correr(tmp, MetodoEnergia.ULTIMA_MENOS_PRIMERA,
                fila("SM-1", "2025-01-01 00:00:30", "10.00"), fila("SM-1", "2025-01-01 00:01:00", "12.00"),
                fila("MACRO-T-1", "2025-01-01 00:00:30", "20.00"), fila("MACRO-T-1", "2025-01-01 00:01:00", "20.00"));
        BalanceTransformador b = r.porTransformador[0];
        assertEquals(0.0, b.energiaInyectadaKwh, 1e-9);
        assertEquals(0.0, b.porcentajePerdidas, 1e-9);           // no se divide por cero
        assertEquals(ClasificadorPerdidas.SIN_DATOS, b.clasificacion);
        assertEquals(1, r.porCircuito.length);
        assertEquals(0.0, r.porCircuito[0].porcentajePerdidas, 1e-9);
        assertEquals(0, r.transformadoresCriticos.length);
    }

    @Test
    void lasEnergiasDeLosMedidoresSeSumanSinRedondearYSoloElTotalSeRedondea(@TempDir Path tmp) throws Exception {
        // cada medidor consume 0,004 kWh: redondeado uno a uno daria 0,00 + 0,00; la suma 0,008 se redondea a 0,01
        ResultadoAnalitica r = correr(tmp, MetodoEnergia.ULTIMA_MENOS_PRIMERA,
                fila("SM-1", "2025-01-01 00:00:30", "10.000"), fila("SM-1", "2025-01-01 00:01:00", "10.004"),
                fila("SM-2", "2025-01-01 00:00:30", "10.000"), fila("SM-2", "2025-01-01 00:01:00", "10.004"),
                fila("MACRO-T-1", "2025-01-01 00:00:30", "20.000"), fila("MACRO-T-1", "2025-01-01 00:01:00", "20.500"));
        BalanceTransformador b = r.porTransformador[0];
        assertEquals(0.50, b.energiaInyectadaKwh, 1e-9);
        assertEquals(0.01, b.energiaMedidoresKwh, 1e-9);
        assertEquals(0.49, b.perdidasKwh, 1e-9);                 // sobre los totales ya redondeados
        assertEquals(98.0, b.porcentajePerdidas, 1e-9);
    }

    @Test
    void clasificadorDistingueNormalAltoRiesgoYSinDatos() {
        ClasificadorPerdidas c = new ClasificadorPerdidas(ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA));
        assertEquals(ClasificadorPerdidas.NORMAL, c.clasificar(new BalanceTransformador("T", "C", 1, 100, 97, 3, 3.0, "", 1, 1, 0)));
        assertEquals(ClasificadorPerdidas.ALTO_RIESGO, c.clasificar(new BalanceTransformador("T", "C", 1, 100, 80, 20, 20.0, "", 1, 1, 0)));
        assertEquals(ClasificadorPerdidas.SIN_DATOS, c.clasificar(new BalanceTransformador("T", "C", 1, 0, 5, -5, 0.0, "", 1, 1, 0)));
        assertEquals(ClasificadorPerdidas.SIN_DATOS, c.clasificar(new BalanceTransformador("T", "C", 1, -1, 5, -6, 0.0, "", 1, 1, 0)));
    }

    @Test
    void fabricaDeTareasExigeMesesValidos(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("t.csv");
        Files.write(csv, (CABECERA + fila("SM-1", "2025-01-01 00:00:30", "1.0")).getBytes(StandardCharsets.UTF_8));
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));
        ConfigAnalitica config = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA);
        MapaTopologia mapa = mapaMinimo();
        assertThrows(IllegalArgumentException.class, () -> FabricaTareas.crear(mapa, indice, config, 0, 12, null));
        assertThrows(IllegalArgumentException.class, () -> FabricaTareas.crear(mapa, indice, config, 1, 13, null));
        assertThrows(IllegalArgumentException.class, () -> FabricaTareas.crear(mapa, indice, config, 3, 2, null));
    }

    @Test
    void balanceConDatosEnOrdenMesPrimeroDaElResultadoEsperado(@TempDir Path tmp) throws Exception {
        // orden real del dataset: mes, y dentro del mes SM-1, SM-2 y al final el macromedidor
        ResultadoAnalitica r = correr(tmp, MetodoEnergia.ULTIMA_MENOS_PRIMERA,
                fila("SM-1", "2025-01-30 00:00:30", "10.00"), fila("SM-1", "2025-01-31 00:00:30", "11.00"),
                fila("SM-2", "2025-01-30 00:00:30", "20.00"), fila("SM-2", "2025-01-31 00:00:30", "20.50"),
                fila("MACRO-T-1", "2025-01-30 00:00:30", "100.00"), fila("MACRO-T-1", "2025-01-31 00:00:30", "101.60"),
                fila("SM-1", "2025-02-01 00:00:30", "11.50"), fila("SM-1", "2025-02-02 00:00:30", "12.50"),
                fila("SM-2", "2025-02-01 00:00:30", "20.80"), fila("SM-2", "2025-02-02 00:00:30", "21.30"),
                fila("MACRO-T-1", "2025-02-01 00:00:30", "102.00"), fila("MACRO-T-1", "2025-02-02 00:00:30", "103.60"));
        assertEquals(2, r.porTransformador.length);
        for (BalanceTransformador b : r.porTransformador) {      // enero y febrero dan lo mismo: 1,60 / 1,50 / 0,10
            assertEquals(1.60, b.energiaInyectadaKwh, 1e-9, "mes " + b.mes);
            assertEquals(1.50, b.energiaMedidoresKwh, 1e-9, "mes " + b.mes);
            assertEquals(0.10, b.perdidasKwh, 1e-9, "mes " + b.mes);
            assertEquals(2, b.medidoresConDatos);
        }
    }

    /** Telemetria en orden mes-primero (como el dataset real) con enero y febrero para SM-1, SM-2 y el macromedidor. */
    private static IndiceTelemetria indiceEneroFebrero(Path tmp, Path csv) throws Exception {
        Files.write(csv, (CABECERA
                + fila("SM-1", "2025-01-30 00:00:30", "10.00") + fila("SM-1", "2025-01-31 00:00:30", "11.00")
                + fila("SM-2", "2025-01-30 00:00:30", "20.00") + fila("SM-2", "2025-01-31 00:00:30", "20.50")
                + fila("MACRO-T-1", "2025-01-30 00:00:30", "100.00") + fila("MACRO-T-1", "2025-01-31 00:00:30", "101.60")
                + fila("SM-1", "2025-02-01 00:00:30", "11.50") + fila("SM-1", "2025-02-02 00:00:30", "12.50")
                + fila("SM-2", "2025-02-01 00:00:30", "20.80") + fila("SM-2", "2025-02-02 00:00:30", "21.30")
                + fila("MACRO-T-1", "2025-02-01 00:00:30", "102.00") + fila("MACRO-T-1", "2025-02-02 00:00:30", "104.60"))
                .getBytes(StandardCharsets.UTF_8));
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        return IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
    }

    @Test
    void ultimaMenosUltimaMesAnteriorIncluyeElSegmentoDelMesAnteriorYCalculaAMano(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("t.csv");
        IndiceTelemetria indice = indiceEneroFebrero(tmp, csv);
        MapaTopologia mapa = mapaMinimo();
        ConfigAnalitica config = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR);

        // pidiendo solo febrero, la tarea trae tambien enero (3 dispositivos x 2 meses); con el otro metodo, solo febrero
        TareaBalance tarea = FabricaTareas.crear(mapa, indice, config, 2, 2, null).get(0);
        assertEquals(6, tarea.segmentos.length);
        TareaBalance soloFebrero = FabricaTareas.crear(mapa, indice,
                ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA), 2, 2, null).get(0);
        assertEquals(3, soloFebrero.segmentos.length);

        // a mano (febrero): macro 104,60 - 101,60 = 3,00; SM-1 12,50 - 11,00 = 1,50; SM-2 21,30 - 20,50 = 0,80
        // medidores = 2,30; perdidas = 0,70; 0,70 / 3,00 = 23,33 %
        ResultadoAnalitica r = EjecutorSecuencial.ejecutar(csv, mapa, indice, null, config, 2, 2, null, "mes-anterior");
        assertEquals(1, r.porTransformador.length);
        BalanceTransformador b = r.porTransformador[0];
        assertEquals(2, b.mes);
        assertEquals(3.00, b.energiaInyectadaKwh, 1e-9);
        assertEquals(2.30, b.energiaMedidoresKwh, 1e-9);
        assertEquals(0.70, b.perdidasKwh, 1e-9);
        assertEquals(23.33, b.porcentajePerdidas, 0.01);
        assertEquals(2, b.medidoresConDatos);
    }

    @Test
    void macromedidorConDatosSoloEnElMesAnteriorSePideNoPasaLaValidacion(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("t.csv");
        // el macro solo tiene enero; se piden febrero y marzo con el metodo que amplia un mes hacia atras
        Files.write(csv, (CABECERA + fila("SM-1", "2025-01-30 00:00:30", "10.00")
                + fila("MACRO-T-1", "2025-01-30 00:00:30", "100.00")).getBytes(StandardCharsets.UTF_8));
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"), csv);
        MapaTopologia mapa = mapaMinimo();
        ConfigAnalitica config = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> FabricaTareas.crear(mapa, indice, config, 2, 3, null));
        assertTrue(e.getMessage().contains("MACRO-T-1") && e.getMessage().contains("2 a 3"), e.getMessage());
    }

    @Test
    void segmentoQueEmpiezaConOtroDispositivoLanzaErrorClaro(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("t.csv");
        Files.write(csv, (CABECERA + fila("SM-1", "2025-01-01 00:00:30", "10.00")
                + fila("SM-2", "2025-01-01 00:00:30", "20.00")).getBytes(StandardCharsets.UTF_8));
        new ConstructorIndice(csv, tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));
        // tarea con el segmento de SM-1 pero rotulado como SM-2: el indice "no corresponde" al archivo
        TareaBalance tarea = new TareaBalance();
        tarea.idTarea = "mala";
        tarea.transformerId = "T-1";
        tarea.circuitId = "MT-1";
        tarea.macromedidorId = "MACRO-T-1";
        tarea.mesDesde = 1;
        tarea.mesHasta = 1;
        tarea.medidoresEsperados = 2;
        SmartGrid.Segmento real = indice.segmento("SM-1", 1);
        tarea.segmentos = new SmartGrid.Segmento[] {new SmartGrid.Segmento("SM-2", real.offsetInicio, real.offsetFin)};
        CalculadorBalance calculador = new CalculadorBalance(ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> calculador.procesar(tarea, csv));
        assertTrue(e.getMessage().contains("indice") && e.getMessage().contains("SM-2"), e.getMessage());
    }

    @Test
    void medidoresEsperadosDeLaTareaSaleDeLaTopologia(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.Resultado muestra = GeneradorMuestra.generar(tmp.resolve("datos"), new GeneradorMuestra.Parametros());
        new ConstructorIndice(muestra.carpeta.resolve(ArchivosDataset.TELEMETRIA), tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(muestra.carpeta));
        List<TareaBalance> tareas = FabricaTareas.crear(mapa, indice,
                ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA), 1, 12, null);
        assertEquals(4, tareas.size());
        for (TareaBalance t : tareas) {
            assertEquals(8, t.medidoresEsperados);
            assertEquals(18, t.segmentos.length);                // (macro + 8 medidores) x 2 meses (31 ene y 1 feb)
            for (int i = 1; i < t.segmentos.length; i++) {       // ordenados por posicion en el archivo
                assertTrue(t.segmentos[i - 1].offsetInicio < t.segmentos[i].offsetInicio);
            }
        }
    }

    @Test
    void unMedidorDeLaTopologiaSinLecturasNoRompeNiCambiaLosValores(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.Resultado muestra = GeneradorMuestra.generar(tmp.resolve("datos"), new GeneradorMuestra.Parametros());
        // se anade a la topologia un medidor de T-101 que no aparece en la telemetria
        Files.write(muestra.carpeta.resolve(ArchivosDataset.MEDIDORES),
                "SM-9999,T-101,Residencial,3.46,-76.51,2\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        new ConstructorIndice(muestra.carpeta.resolve(ArchivosDataset.TELEMETRIA), tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));

        ResultadoAnalitica res = EjecutorSecuencial.ejecutar(muestra.carpeta, indice,
                ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA), 1, 12, null, "prueba-sm9999");
        for (BalanceTransformador b : res.porTransformador) {
            assertEquals(b.transformerId.equals("T-101") ? 9 : 8, b.medidoresEsperados, b.transformerId);
            assertEquals(8, b.medidoresConDatos, b.transformerId);
        }
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(Arrays.asList(res.porTransformador),
                LectorReferenciaCsv.leer(muestra.carpeta.resolve(ArchivosDataset.REFERENCIA)));
        assertEquals(0, v.diferencias(), String.join("\n", v.filasQueNoCuadran));
    }

    @ParameterizedTest
    @EnumSource(MetodoEnergia.class)
    void muestraQueCruzaNoviembreYDiciembreCuadraConAmbosMetodos(MetodoEnergia metodo, @TempDir Path tmp) throws Exception {
        GeneradorMuestra.Parametros p = new GeneradorMuestra.Parametros();
        p.metodoEnergia = metodo;
        p.fechaInicial = LocalDate.of(2025, 11, 30);              // 30 de noviembre y 1 de diciembre
        GeneradorMuestra.Resultado muestra = GeneradorMuestra.generar(tmp.resolve("datos"), p);
        new ConstructorIndice(muestra.carpeta.resolve(ArchivosDataset.TELEMETRIA), tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));
        List<BalanceTransformador> referencia = LectorReferenciaCsv.leer(muestra.carpeta.resolve(ArchivosDataset.REFERENCIA));
        ConfigAnalitica config = ConfigAnalitica.porDefecto(metodo);

        // anio completo (meses 1 a 12): solo hay datos de noviembre y diciembre
        ResultadoAnalitica anio = EjecutorSecuencial.ejecutar(muestra.carpeta, indice, config, 1, 12, null, "prueba-anio");
        assertEquals(8, anio.porTransformador.length);            // 4 transformadores x (nov, dic)
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(Arrays.asList(anio.porTransformador), referencia);
        assertEquals(8, v.filasComparadas);
        assertEquals(0, v.diferencias(), String.join("\n", v.filasQueNoCuadran));
        assertEquals(0, v.filasReferenciaSinCalculo);
        assertEquals(0, v.filasSinReferencia);

        // solo diciembre: con ULTIMA_MENOS_ULTIMA_MES_ANTERIOR la base es la ultima lectura de noviembre
        ResultadoAnalitica dic = EjecutorSecuencial.ejecutar(muestra.carpeta, indice, config, 12, 12, null, "prueba-dic");
        assertEquals(4, dic.porTransformador.length);
        ValidadorReferencia.Resultado vDic = ValidadorReferencia.validar(Arrays.asList(dic.porTransformador), referencia);
        assertEquals(0, vDic.diferencias(), String.join("\n", vDic.filasQueNoCuadran));
        assertEquals(4, vDic.filasReferenciaSinCalculo);          // las 4 de noviembre no se calcularon
    }

    @Test
    void elValidadorNoSeConfundeConUnaCorridaIncompleta(@TempDir Path tmp) throws Exception {
        GeneradorMuestra.Resultado muestra = GeneradorMuestra.generar(tmp.resolve("datos"), new GeneradorMuestra.Parametros());
        new ConstructorIndice(muestra.carpeta.resolve(ArchivosDataset.TELEMETRIA), tmp.resolve("idx")).construir();
        IndiceTelemetria indice = IndiceTelemetria.cargar(tmp.resolve("idx"));
        ResultadoAnalitica res = EjecutorSecuencial.ejecutar(muestra.carpeta, indice,
                ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA), 1, 12, Arrays.asList("T-101"), "uno");
        ValidadorReferencia.Resultado v = ValidadorReferencia.validar(Arrays.asList(res.porTransformador),
                LectorReferenciaCsv.leer(muestra.carpeta.resolve(ArchivosDataset.REFERENCIA)));
        assertEquals(2, v.filasComparadas);
        assertEquals(6, v.filasReferenciaSinCalculo);            // 3 transformadores x 2 meses sin calcular
    }
}
