package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.Credencial;
import SmartGrid.ResultadoAnalitica;
import java.nio.file.Path;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R14 en el monolito: regulador01 (rol Operador, una zona) consulta su zona y una ajena. */
class ConsultaExternaMonolitoTest {

    /** Guarda una corrida con un balance en enero para un transformador de la zona dada. */
    private static void guardarCorrida(MonolitoDePrueba m, String zona) throws Exception {
        String transformador = null;
        for (String t : m.mapa.transformadores()) {
            if (zona.equals(m.mapa.zonaDe(t))) {
                transformador = t;
                break;
            }
        }
        BalanceTransformador b = new BalanceTransformador(transformador, m.mapa.circuitoDe(transformador), 1,
                1000.0, 900.0, 100.0, 10.0, "ALTO RIESGO (Pérdidas no técnicas / Fraude severo)", 4, 5, 0);
        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = "corrida-prueba";
        r.porTransformador = new BalanceTransformador[] {b};
        m.repositorio.guardarResultado(r);
    }

    @Test
    void reguladorConsultaSuZonaYRecibeIndicesEHistorial(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String propia = Collections.min(m.mapa.zonas());
            guardarCorrida(m, propia);
            Credencial c = m.credencial("regulador01");

            var indices = m.consultaExterna().consultarIndices(c, propia, 1, 12);
            var historial = m.consultaExterna().consultarHistorialConsumo(c, propia, 1, 12);

            assertEquals(1, indices.length);
            assertEquals(propia, indices[0].zona);
            assertEquals(10.0, indices[0].porcentajePerdidas, 1e-9);
            assertEquals(1, indices[0].transformadoresAltoRiesgo);
            assertEquals(1, historial.length);
            assertEquals(900.0, historial[0].energiaKwh, 1e-9);
        }
    }

    @Test
    void reguladorNoPuedeConsultarUnaZonaAjena(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String propia = Collections.min(m.mapa.zonas());
            assertTrue(m.mapa.zonas().size() >= 2, "la muestra debe tener al menos dos zonas");
            String ajena = null;
            for (String z : m.mapa.zonas()) {
                if (!z.equals(propia)) {
                    ajena = z;
                }
            }
            final String zonaAjena = ajena;
            guardarCorrida(m, zonaAjena);
            // el cliente intenta colar la zona ajena en su credencial: se ignora
            Credencial c = m.credencial("regulador01");
            Credencial tramposa = new Credencial(c.token, new String[] {zonaAjena});

            AccesoDenegado e = assertThrows(AccesoDenegado.class,
                    () -> m.consultaExterna().consultarIndices(tramposa, zonaAjena, 1, 12));
            assertTrue(e.razon.contains("zona no permitida"));
            assertThrows(AccesoDenegado.class,
                    () -> m.consultaExterna().consultarHistorialConsumo(tramposa, zonaAjena, 1, 12));
        }
    }

    @Test
    void sinSesionOConTokenFalsoSeDeniega(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String propia = Collections.min(m.mapa.zonas());
            Credencial falsa = new Credencial("token-inventado", new String[] {propia});
            assertThrows(AccesoDenegado.class, () -> m.consultaExterna().consultarIndices(falsa, propia, 1, 12));
        }
    }
}
