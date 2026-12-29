package ami.comun.eventos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import org.junit.jupiter.api.Test;

class ExtractorCamposTest {

    private final ExtractorCampos extractor = new ExtractorCampos();

    private static Lectura buena() {
        return new Lectura("SM-0001", "T-101", 1735689630000L, 119.6, 0.863, 4411.13, "NORMAL", 1L);
    }

    @Test
    void lecturaBuenaEsValida() {
        ExtractorCampos.Resultado r = extractor.validar(buena());
        assertTrue(r.valida);
        assertTrue(r.motivo.isEmpty());
    }

    @Test
    void idsVaciosSonInvalidos() {
        Lectura l = buena();
        l.meterId = " ";
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.transformerId = "";
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.codigoEvento = "";
        assertFalse(extractor.validar(l).valida);
    }

    @Test
    void timestampDebeSerPositivo() {
        Lectura l = buena();
        l.tsMedicion = 0;
        ExtractorCampos.Resultado r = extractor.validar(l);
        assertFalse(r.valida);
        assertTrue(r.motivo.contains("tsMedicion"));
    }

    @Test
    void numerosNoFinitosONegativosSonInvalidos() {
        Lectura l = buena();
        l.voltajeRms = Double.NaN;
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.potenciaActivaKw = Double.POSITIVE_INFINITY;
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.energiaAcumuladaKwh = -1;
        ExtractorCampos.Resultado r = extractor.validar(l);
        assertFalse(r.valida);
        assertTrue(r.motivo.contains("energiaAcumuladaKwh"));
    }

    @Test
    void lecturaNulaEsInvalida() {
        assertFalse(extractor.validar(null).valida);
    }

    @Test
    void potenciaNegativaEsValidaPorqueEsUnaInyeccion() {
        Lectura l = buena();
        l.potenciaActivaKw = -2.5;
        assertTrue(extractor.validar(l).valida);
    }

    @Test
    void siguenRechazandoseNoFinitosYNegativosDeVoltajeYEnergia() {
        Lectura l = buena();
        l.voltajeRms = -1;
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.energiaAcumuladaKwh = Double.NaN;
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.potenciaActivaKw = Double.NEGATIVE_INFINITY;
        assertFalse(extractor.validar(l).valida);
        l = buena();
        l.tsMedicion = -5;
        assertFalse(extractor.validar(l).valida);
    }

    @Test
    void cuentaLosRechazosPorMotivo() {
        ExtractorCampos propio = new ExtractorCampos();
        Lectura sinId = buena();
        sinId.meterId = "";
        Lectura sinId2 = buena();
        sinId2.meterId = " ";
        Lectura sinTs = buena();
        sinTs.tsMedicion = 0;
        propio.validar(sinId);
        propio.validar(sinId2);
        propio.validar(sinTs);
        propio.validar(buena());                                // las validas no cuentan
        java.util.Map<String, Long> m = propio.rechazosPorMotivo();
        assertEquals(2L, m.get("meterId vacio"));
        assertEquals(1L, m.get("tsMedicion debe ser mayor que 0"));
        assertEquals(2, m.size());
    }
}
