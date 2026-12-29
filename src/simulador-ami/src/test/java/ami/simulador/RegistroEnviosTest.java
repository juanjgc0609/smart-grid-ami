package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import ami.simulador.metricas.RegistroEnvios;
import ami.simulador.canal.ResultadoEnvio;
import SmartGrid.Lectura;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RegistroEnviosTest {
    @Test void planNominalNumericoSinFases() {
        var perfil = PerfilCarga.parsear("1:15,2:60");
        assertEquals(1.5, Simulador.planNominal(perfil, 0, 3, 3));
        assertEquals(6, Simulador.planNominal(perfil, 1, 3, 3));
        assertEquals(3, Simulador.planNominal(perfil, 2, 2.5, 3));
    }
    @Test void criticaConAckParcialTieneColumnaPropia(@TempDir Path tmp) throws Exception {
        var r = new RegistroEnvios();
        r.critica(0, new Lectura("M","T",1,120,1,1,"LAST_GASP",2), "NORMAL", "INYECTADO", ResultadoEnvio.exito(2,1,1));
        r.terminar(); r.escribir(tmp,"parcial","d","s");
        var envios = Files.readAllLines(tmp.resolve("envios_parcial.csv"));
        assertTrue(envios.get(0).endsWith("criticas_ack_parcial"));
        assertTrue(envios.get(1).endsWith(",1"));
        // en el resumen, criticas_reintentos se agrego al final: criticas_ack_parcial queda penultima
        var resumen = Files.readAllLines(tmp.resolve("resumen_parcial.csv"));
        assertTrue(resumen.get(0).endsWith("criticas_ack_parcial,criticas_reintentos,criticas_invalidas,criticas_descartadas,lecturas_terminal"));
        assertTrue(resumen.get(1).endsWith(",1,0,0,0,0"));
    }
    @Test void separaEstadosYPercentilesSoloExitosos() {
        var r = new RegistroEnvios(); r.iniciar();
        r.registrar(0, ResultadoEnvio.exito(4, 3, 2_000_000));
        r.registrar(0, ResultadoEnvio.fallo(5, 999_000_000));
        r.registrar(0, ResultadoEnvio.fallo(6, -1)); r.terminar();
        assertEquals(3, r.aceptados()); assertEquals(1, r.rechazados());
        assertEquals(5, r.sinConfirmar()); assertEquals(6, r.perdidos());
        assertEquals(2, r.latencias().p99);
        assertEquals(3/r.duracionSeg(), r.throughputMedio());
    }
    @Test void terminarEsIdempotenteYRechazaRegistrosTardios() {
        var r = new RegistroEnvios(); r.iniciar(); r.terminar();
        double d = r.duracionSeg(); r.terminar(); r.registrar(0, ResultadoEnvio.exito(2,2,1));
        r.fijarCriticosInyectados(3);
        assertEquals(d,r.duracionSeg()); assertEquals(0,r.enviados()); assertEquals(0,r.criticosInyectados());
        assertEquals(0,r.ticksAtrasados());
    }
    @Test void csvConservaSegundoEmisionCriticasYColumnas(@TempDir Path tmp) throws Exception {
        var r = new RegistroEnvios(); r.iniciar(); r.emisorCreado(); r.emisorTerminado(true);
        r.ticksPlanificados(1,3); r.tickEjecutado(System.nanoTime()-20_000_000, System.nanoTime());
        var exito = ResultadoEnvio.exito(1,1,1_000_000);
        r.registrar(1,exito);
        r.critica(1,new Lectura("SM-1","T-1",1,120,1,1,"TAMPER_ALARM",2),"TAMPER_ALARM","REAL",exito);
        r.terminar(); r.escribir(tmp,"test","monolito","replay");
        for (String prefijo : new String[]{"envios_","resumen_","criticas_"}) {
            var filas=Files.readAllLines(tmp.resolve(prefijo+"test.csv"));
            int columnas=filas.get(0).split(",",-1).length;
            for(String fila: filas) assertEquals(columnas, fila.split(",",-1).length, fila);
        }
        var csv=Files.readAllLines(tmp.resolve("envios_test.csv"));
        assertTrue(csv.get(2).startsWith("1,1,1,1,0,0,"));
        assertTrue(Files.readString(tmp.resolve("criticas_test.csv")).contains("TAMPER_ALARM,REAL,ACEPTADO"));
        assertEquals(1,r.emisoresDetenidosPorError());
    }
}
