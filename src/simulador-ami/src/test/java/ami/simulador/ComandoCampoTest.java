package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import ami.simulador.campo.ComandoCampo;
import org.junit.jupiter.api.Test;

class ComandoCampoTest {
    @Test void analizaComandosValidos() {
        for (var tipo : new ComandoCampo.Tipo[]{ComandoCampo.Tipo.AYUDA, ComandoCampo.Tipo.CODIGOS,
                ComandoCampo.Tipo.ESTADO, ComandoCampo.Tipo.SALIR})
            assertEquals(tipo, ComandoCampo.analizar(tipo.name().toLowerCase()).tipo());
        var medidor = ComandoCampo.analizar("  INYECTAR medidor SM-0001 last_gasp  ");
        assertEquals(ComandoCampo.Tipo.MEDIDOR, medidor.tipo());
        assertEquals("SM-0001", medidor.destino());
        assertEquals("LAST_GASP", medidor.codigo());
        assertEquals(ComandoCampo.Tipo.TRANSFORMADOR,
                ComandoCampo.analizar("inyectar transformador T-101 TAMPER_ALARM").tipo());
    }

    @Test void analizaInyectarTerminal() {
        var c = ComandoCampo.analizar("inyectar terminal TP-T-101 voltage_sag");
        assertEquals(ComandoCampo.Tipo.TERMINAL, c.tipo());
        assertEquals("TP-T-101", c.destino());
        assertEquals("VOLTAGE_SAG", c.codigo());
    }

    @Test void rechazaSintaxisInvalidaSinEfectos() {
        for (String linea : new String[]{null, "", "  ", "salirr", "estado extra", "inyectar",
                "inyectar medidor SM-1", "inyectar circuito MT-1 LAST_GASP",
                "inyectar medidor SM-1 LAST_GASP extra"})
            assertThrows(IllegalArgumentException.class, () -> ComandoCampo.analizar(linea));
    }

    @Test void analizaReportesYReportar() {
        assertEquals(ComandoCampo.Tipo.REPORTES, ComandoCampo.analizar("reportes").tipo());
        var c = ComandoCampo.analizar("  REPORTAR CUAD-03 T-101 1 ");
        assertEquals(ComandoCampo.Tipo.REPORTAR, c.tipo());
        assertEquals("CUAD-03", c.tecnico());
        assertEquals("T-101", c.destino());
        assertEquals("1", c.codigo());
        for (String linea : new String[]{"reportar", "reportar CUAD-03", "reportar CUAD-03 T-101", "reportar CUAD-03 T-101 1 extra"})
            assertThrows(IllegalArgumentException.class, () -> ComandoCampo.analizar(linea));
    }
}
