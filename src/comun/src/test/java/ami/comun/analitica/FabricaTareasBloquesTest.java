package ami.comun.analitica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.BalanceTransformador;
import SmartGrid.Circuito;
import SmartGrid.Medidor;
import SmartGrid.TareaBalance;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.dataset.ConstructorIndice;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** crearPorBloques (granularidad de las tareas del Master-Worker) y el metodo de energia que viaja en la tarea. */
class FabricaTareasBloquesTest {

    private static final String CABECERA =
            "meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n";

    private static MapaTopologia mapa() {
        return new MapaTopologia(new Topologia(
                new Circuito[] {new Circuito("MT-1", "Circuito 1", "SUB-1", "Zona A", 13.2)},
                new Transformador[] {new Transformador("T-1", "MT-1", "MACRO-T-1", 75, 0, 0, "b")},
                new Medidor[] {new Medidor("SM-1", "T-1", "Residencial", 0, 0, 2),
                    new Medidor("SM-2", "T-1", "Comercial", 0, 0, 3)}));
    }

    private static String fila(String id, String ts, String energia) {
        return id + ",T-1," + ts + ",120.0,1.0," + energia + ",NORMAL\n";
    }

    /** Enero y febrero para SM-1, SM-2 y el macromedidor, en orden mes-primero. */
    private static IndiceTelemetria indice(Path tmp, Path csv) throws Exception {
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
    void bloquesAnualesDeCincoMesesIncluyenUltimoIncompleto(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("anual.csv");
        var contenido = new StringBuilder(CABECERA);
        for (int mes=1;mes<=12;mes++) contenido.append(fila("MACRO-T-1",String.format("2025-%02d-01 00:00:00",mes),"100"));
        Files.writeString(csv,contenido);
        new ConstructorIndice(csv,tmp.resolve("anual-idx")).construir();
        var idx=IndiceTelemetria.cargar(tmp.resolve("anual-idx"),csv);
        var tareas=FabricaTareas.crearPorBloques(mapa(),idx,ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA),1,12,null,5);
        assertEquals(3,tareas.size());
        assertEquals(11,tareas.get(2).mesDesde);
        assertEquals(12,tareas.get(2).mesHasta);
    }

    @Test
    void omiteBloquesSinMacroPeroValidaElRangoCompleto(@TempDir Path tmp) throws Exception {
        var idx=indice(tmp,tmp.resolve("t.csv"));
        var cfg=ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA);
        assertEquals(2,FabricaTareas.crearPorBloques(mapa(),idx,cfg,1,12,null,1).size());
        assertThrows(IllegalStateException.class,()->FabricaTareas.crearPorBloques(mapa(),idx,cfg,3,12,null,1));
    }

    @Test
    void bloqueDeFebreroIncluyeBaseDeEneroYMetodoInvalidoEsClaro(@TempDir Path tmp) throws Exception {
        Path csv=tmp.resolve("t.csv");
        var idx=indice(tmp,csv);
        var cfg=ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR);
        var tareas=FabricaTareas.crearPorBloques(mapa(),idx,cfg,1,2,null,1);
        var calculador=new CalculadorBalance(cfg);
        assertEquals(3,calculador.procesar(tareas.get(1),csv).get(0).energiaInyectadaKwh,1e-9);
        tareas.get(1).metodoEnergia="NO_EXISTE";
        var error=assertThrows(IllegalArgumentException.class,()->calculador.procesar(tareas.get(1),csv));
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("metodoEnergia"));
    }

    @Test
    void cadaTareaLlevaElMetodoDeEnergiaDeLaConfig(@TempDir Path tmp) throws Exception {
        IndiceTelemetria idx = indice(tmp, tmp.resolve("t.csv"));
        for (MetodoEnergia m : MetodoEnergia.values()) {
            List<TareaBalance> tareas = FabricaTareas.crear(mapa(), idx, ConfigAnalitica.porDefecto(m), 1, 2, null);
            assertEquals(m.name(), tareas.get(0).metodoEnergia);
        }
    }

    @Test
    void crearPorBloquesParteLosMesesYConservaElMetodo(@TempDir Path tmp) throws Exception {
        IndiceTelemetria idx = indice(tmp, tmp.resolve("t.csv"));
        ConfigAnalitica cfg = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA);

        List<TareaBalance> porMes = FabricaTareas.crearPorBloques(mapa(), idx, cfg, 1, 2, null, 1);
        assertEquals(2, porMes.size());                                  // 1 transformador x 2 meses
        assertEquals("balance-T-1-1-1", porMes.get(0).idTarea);
        assertEquals("balance-T-1-2-2", porMes.get(1).idTarea);
        assertEquals(1, porMes.get(0).mesDesde);
        assertEquals(1, porMes.get(0).mesHasta);
        assertEquals(2, porMes.get(1).mesDesde);
        assertEquals(2, porMes.get(1).mesHasta);
        assertEquals("ULTIMA_MENOS_PRIMERA", porMes.get(1).metodoEnergia);
    }

    @Test
    void conTantosMesesPorTareaComoLosPedidosSaleUnaSolaTareaComoCrear(@TempDir Path tmp) throws Exception {
        IndiceTelemetria idx = indice(tmp, tmp.resolve("t.csv"));
        ConfigAnalitica cfg = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA);
        List<TareaBalance> bloques = FabricaTareas.crearPorBloques(mapa(), idx, cfg, 1, 2, null, 12);
        List<TareaBalance> normal = FabricaTareas.crear(mapa(), idx, cfg, 1, 2, null);
        assertEquals(1, bloques.size());
        assertEquals(normal.get(0).idTarea, bloques.get(0).idTarea);
        assertEquals(normal.get(0).segmentos.length, bloques.get(0).segmentos.length);
    }

    /** Bytes que leen en total las tareas (suma de sus segmentos). */
    private static long bytesDeLasTareas(List<TareaBalance> tareas) {
        long total = 0;
        for (TareaBalance t : tareas) {
            for (var s : t.segmentos) {
                total += s.offsetFin - s.offsetInicio;
            }
        }
        return total;
    }

    /** Bytes del indice de los dispositivos de T-1 entre dos meses. */
    private static long bytesDelIndice(IndiceTelemetria idx, int mesDesde, int mesHasta) {
        long total = 0;
        for (String dispositivo : List.of("MACRO-T-1", "SM-1", "SM-2")) {
            for (var s : idx.segmentos(dispositivo, mesDesde, mesHasta)) {
                total += s.offsetFin - s.offsetInicio;
            }
        }
        return total;
    }

    @Test
    void conUnaTareaDeDoceMesesNadaSeLeeDosVeces(@TempDir Path tmp) throws Exception {
        IndiceTelemetria idx = indice(tmp, tmp.resolve("t.csv"));
        ConfigAnalitica cfg = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR);
        List<TareaBalance> tareas = FabricaTareas.crearPorBloques(mapa(), idx, cfg, 1, 12, null, 12);
        assertEquals(1, tareas.size());
        // la suma de los bytes de las tareas es exactamente la del indice
        assertEquals(bytesDelIndice(idx, 1, 12), bytesDeLasTareas(tareas));
    }

    @Test
    void conUnMesPorTareaElMesAnteriorSeLeeDosVeces(@TempDir Path tmp) throws Exception {
        IndiceTelemetria idx = indice(tmp, tmp.resolve("t.csv"));
        ConfigAnalitica cfg = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR);
        List<TareaBalance> tareas = FabricaTareas.crearPorBloques(mapa(), idx, cfg, 1, 2, null, 1);
        assertEquals(2, tareas.size());
        // la tarea de febrero vuelve a leer enero: se lee de mas exactamente los bytes de enero
        assertEquals(bytesDelIndice(idx, 1, 2) + bytesDelIndice(idx, 1, 1), bytesDeLasTareas(tareas));
    }

    @Test
    void validaTamanoYRango(@TempDir Path tmp) throws Exception {
        IndiceTelemetria idx = indice(tmp, tmp.resolve("t.csv"));
        ConfigAnalitica cfg = ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA);
        MapaTopologia mapa = mapa();
        assertThrows(IllegalArgumentException.class, () -> FabricaTareas.crearPorBloques(mapa, idx, cfg, 1, 2, null, 0));
        assertThrows(IllegalArgumentException.class, () -> FabricaTareas.crearPorBloques(mapa, idx, cfg, 0, 2, null, 1));
        assertThrows(IllegalArgumentException.class, () -> FabricaTareas.crearPorBloques(mapa, idx, cfg, 3, 2, null, 1));
    }

    @Test
    void elCalculadorUsaElMetodoDeLaTareaYNoElDeSuConfig(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("t.csv");
        IndiceTelemetria idx = indice(tmp, csv);
        // la tarea se arma con ULTIMA_MENOS_ULTIMA_MES_ANTERIOR (trae enero para la base de febrero)
        TareaBalance tarea = FabricaTareas.crear(mapa(), idx,
                ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR), 2, 2, null).get(0);
        // el trabajador tiene un .cfg DISTINTO (ULTIMA_MENOS_PRIMERA): debe mandar el metodo de la tarea
        CalculadorBalance trabajador = new CalculadorBalance(ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA));
        BalanceTransformador b = trabajador.procesar(tarea, csv).get(0);
        assertEquals(3.00, b.energiaInyectadaKwh, 1e-9);                 // 104,60 - 101,60 (con ULTIMA_MENOS_PRIMERA daria 2,60)
        assertEquals(2.30, b.energiaMedidoresKwh, 1e-9);
    }
}
