package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConfigSimuladorTest {
    @Test void terminalNoRequiereProxyDeReportes() {
        var p = propiedades(); p.put("Simulador.Terminal", "true");
        assertTrue(ConfigSimulador.desde(p).terminal);
    }
    private Map<String,String> propiedades() {
        return new HashMap<>(Map.of("Ingesta.Proxy", "Ingesta:tcp -p 11000"));
    }
    @Test void valoresPorDefecto() {
        var c = ConfigSimulador.desde(propiedades());
        assertEquals(0, c.hilos);
        assertTrue(c.desfase);
        assertEquals(10, c.relocalizarSeg);
        assertEquals(java.util.List.of("LAST_GASP"), c.codigosCriticos);
    }
    @Test void rechazaPropiedadMalEscritaConListaDeClaves() {
        var p = propiedades(); p.put("Simulador.Facto", "10");
        String mensaje = assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p)).getMessage();
        assertTrue(mensaje.contains("Simulador.Facto"));
        assertTrue(mensaje.contains("Simulador.Factor"));
    }
    @Test void acumulaRangosInvalidosYArchivoInexistente() {
        var p = propiedades();
        p.put("Simulador.Factor", "Infinity"); p.put("Fallos.Perdida", "-1");
        p.put("Simulador.Transformadores", "9999999999999999999999999");
        p.put("Simulador.EventosProgramados", "no-existe-archivo.csv");
        String m = assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p)).getMessage();
        assertTrue(m.contains("Simulador.Factor")); assertTrue(m.contains("Fallos.Perdida"));
        assertTrue(m.contains("archivo inexistente")); assertTrue(m.contains("Transformadores"));
    }
    @Test void limitaLotePorTamanoDelMensaje() {
        var p = propiedades(); p.put("Ice.MessageSizeMax", "1"); p.put("Simulador.LoteTamano", "100");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p)).getMessage().contains("LoteTamano"));
    }
    @Test void reliableMessagingValoresPorDefecto() {
        var c = ConfigSimulador.desde(propiedades());
        assertEquals(1000, c.reintentoMs);
        assertEquals(50, c.loteConfiable);
        assertEquals(java.nio.file.Paths.get("outbox"), c.outbox);
        assertEquals(5000, c.cierreConfiableMs);
    }
    @Test void reliableMessagingAceptaValoresValidos() {
        var p = propiedades();
        p.put("Simulador.ReintentoMs", "250"); p.put("Simulador.LoteConfiable", "10");
        p.put("Simulador.Outbox", "mi-outbox"); p.put("Simulador.CierreConfiableMs", "0");
        var c = ConfigSimulador.desde(p);
        assertEquals(250, c.reintentoMs); assertEquals(10, c.loteConfiable);
        assertEquals(java.nio.file.Paths.get("mi-outbox"), c.outbox); assertEquals(0, c.cierreConfiableMs);
    }
    @Test void reliableMessagingRechazaRangosInvalidos() {
        var p = propiedades();
        p.put("Simulador.ReintentoMs", "0"); p.put("Simulador.LoteConfiable", "0"); p.put("Simulador.CierreConfiableMs", "-1");
        String m = assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p)).getMessage();
        assertTrue(m.contains("Simulador.ReintentoMs")); assertTrue(m.contains("Simulador.LoteConfiable"));
        assertTrue(m.contains("Simulador.CierreConfiableMs"));
    }
    @Test void limitaLoteConfiablePorTamanoDelMensaje() {
        var p = propiedades(); p.put("Ice.MessageSizeMax", "1"); p.put("Simulador.LoteTamano", "1"); p.put("Simulador.LoteConfiable", "50");
        String m = assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p)).getMessage();
        assertTrue(m.contains("LoteConfiable")); assertFalse(m.contains("LoteTamano"));
    }
    @Test void terminalesDeCampoValoresPorDefectoYValidos() {
        var c = ConfigSimulador.desde(propiedades());
        assertEquals(0, c.terminalesCampo); assertEquals(10, c.terminalCadenciaTicks);
        var p = propiedades(); p.put("Simulador.TerminalesCampo", "3"); p.put("Simulador.TerminalCadenciaTicks", "4");
        c = ConfigSimulador.desde(p);
        assertEquals(3, c.terminalesCampo); assertEquals(4, c.terminalCadenciaTicks);
    }
    @Test void terminalesDeCampoRechazaRangosInvalidos() {
        var p = propiedades(); p.put("Simulador.TerminalesCampo", "-1"); p.put("Simulador.TerminalCadenciaTicks", "0");
        String m = assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p)).getMessage();
        assertTrue(m.contains("Simulador.TerminalesCampo")); assertTrue(m.contains("Simulador.TerminalCadenciaTicks"));
    }
    @Test void clavesViejasDeReportesYaNoSeAceptan() {
        var p = propiedades(); p.put("Reportes.Proxy", "x");
        assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p));
    }
    @Test void rechazaCodigosNoCriticos() {
        var p = propiedades(); p.put("Simulador.CodigosCriticos", "OVERLOAD,INVENTADO");
        assertThrows(IllegalArgumentException.class, () -> ConfigSimulador.desde(p));
    }
    @Test void permiteCodigosConfiguradosEnTablaDeEventos() {
        var p = propiedades(); p.put("Eventos.PRUEBA", "CORTE"); p.put("Simulador.CodigosCriticos", "PRUEBA");
        assertEquals(java.util.List.of("PRUEBA"), ConfigSimulador.desde(p).codigosCriticos);
    }
}
