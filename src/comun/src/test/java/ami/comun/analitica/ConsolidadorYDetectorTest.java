package ami.comun.analitica;

import static org.junit.jupiter.api.Assertions.assertEquals;

import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pruebas con datos pequenos escritos a mano. */
class ConsolidadorYDetectorTest {

    private static BalanceTransformador balance(String tr, String circuito, int mes, double inyectada,
                                                double medidores, boolean alto) {
        BalanceTransformador b = new BalanceTransformador();
        b.transformerId = tr;
        b.circuitId = circuito;
        b.mes = mes;
        b.energiaInyectadaKwh = inyectada;
        b.energiaMedidoresKwh = medidores;
        b.perdidasKwh = inyectada - medidores;
        b.porcentajePerdidas = b.perdidasKwh / inyectada * 100;
        b.clasificacion = alto ? ClasificadorPerdidas.ALTO_RIESGO : ClasificadorPerdidas.NORMAL;
        return b;
    }

    @Test
    void consolidaPorCircuitoYMes() {
        List<BalanceTransformador> lista = Arrays.asList(
                balance("T-101", "MT-01", 1, 100.0, 90.0, false),
                balance("T-102", "MT-01", 1, 200.0, 160.0, true),
                balance("T-201", "MT-02", 1, 50.0, 49.0, false),
                balance("T-101", "MT-01", 2, 100.0, 96.0, false));
        List<BalanceCircuito> c = ConsolidadorCircuitos.consolidar(lista);

        assertEquals(3, c.size());                                 // MT-01 m1, MT-01 m2, MT-02 m1
        assertEquals("MT-01", c.get(0).circuitId);
        assertEquals(1, c.get(0).mes);
        assertEquals(300.0, c.get(0).energiaInyectadaKwh, 1e-9);
        assertEquals(250.0, c.get(0).energiaMedidoresKwh, 1e-9);
        assertEquals(50.0, c.get(0).perdidasKwh, 1e-9);
        assertEquals(16.67, c.get(0).porcentajePerdidas, 1e-9);
        assertEquals(1, c.get(0).transformadoresCriticos);
        assertEquals(2, c.get(1).mes);
        assertEquals(0, c.get(1).transformadoresCriticos);
        assertEquals("MT-02", c.get(2).circuitId);
        assertEquals(2.0, c.get(2).porcentajePerdidas, 1e-9);
    }

    @Test
    void criticoSoloConKMesesConsecutivos() {
        List<BalanceTransformador> lista = new ArrayList<>();
        // A: meses 3,4,5 en alto riesgo -> critico
        for (int m = 1; m <= 6; m++) {
            lista.add(balance("A", "MT-01", m, 100, 80, m >= 3 && m <= 5));
        }
        // B: meses 1,2 y 4,5 en alto riesgo (nunca 3 seguidos) -> no critico
        for (int m = 1; m <= 6; m++) {
            lista.add(balance("B", "MT-02", m, 100, 80, m == 1 || m == 2 || m == 4 || m == 5));
        }
        // C: nunca alto riesgo
        for (int m = 1; m <= 6; m++) {
            lista.add(balance("C", "MT-03", m, 100, 97, false));
        }
        DetectorCriticos detector = new DetectorCriticos(new ConfigAnalitica(10.0, 3, MetodoEnergia.ULTIMA_MENOS_PRIMERA));
        List<String> criticos = detector.transformadoresCriticos(lista);
        assertEquals(Arrays.asList("A"), criticos);
        assertEquals(Arrays.asList("MT-01"), detector.circuitosCriticos(lista, criticos));

        // con K = 2 tambien B es critico
        DetectorCriticos laxo = new DetectorCriticos(new ConfigAnalitica(10.0, 2, MetodoEnergia.ULTIMA_MENOS_PRIMERA));
        assertEquals(Arrays.asList("A", "B"), laxo.transformadoresCriticos(lista));
    }

    @Test
    void clasificadorUsaElUmbralYLasEtiquetasDeLaReferencia() {
        ClasificadorPerdidas c = new ClasificadorPerdidas(ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA));
        assertEquals("NORMAL (Pérdidas técnicas operativas)", c.clasificar(3.49));
        assertEquals("ALTO RIESGO (Pérdidas no técnicas / Fraude severo)", c.clasificar(16.71));
        assertEquals(ClasificadorPerdidas.ALTO_RIESGO, c.clasificar(10.0));
    }
}
