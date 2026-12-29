package ami.cliente.sonda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EstadoOperativo;
import ami.cliente.falso.ServidorFalso;
import ami.cliente.modelo.ModeloRed;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

// Deteccion (sin red) de observadores que pudieron ser retirados en silencio por el servidor.
class SondaLatenciaAvisoTest {

    private static ModeloRed modeloConCambios(boolean conCambio) {
        ModeloRed m = new ModeloRed(5);
        if (conCambio) {
            m.aplicarCambios(new SmartGrid.EstadoTransformador[] {
                ServidorFalso.estado("T-101", "MT-01", "Zona A", EstadoOperativo.Critico, "TAMPER", 2000, 1L)});
        }
        return m;
    }

    @Test
    void avisaSiUnObservadorSinCambiosTieneCompaneroDeLaMismaZonaConCambios() {
        Map<String, Set<String>> zonas = new TreeMap<>();
        zonas.put("operador01", Set.of("Zona A"));
        zonas.put("operador02", Set.of("Zona A"));
        Map<String, ModeloRed> modelos = new TreeMap<>();
        modelos.put("operador01", modeloConCambios(true));
        modelos.put("operador02", modeloConCambios(false));
        String aviso = SondaLatencia.avisoObservadoresSilenciosos(zonas, modelos);
        assertTrue(aviso.contains("operador02"), aviso);
        assertTrue(aviso.contains("timeout"), aviso);
    }

    @Test
    void noAvisaSiElQueTieneCeroEsDeOtraZona() {
        Map<String, Set<String>> zonas = new TreeMap<>();
        zonas.put("operador01", Set.of("Zona A"));
        zonas.put("operador02", Set.of("Zona B"));
        Map<String, ModeloRed> modelos = new TreeMap<>();
        modelos.put("operador01", modeloConCambios(true));
        modelos.put("operador02", modeloConCambios(false));
        assertEquals("", SondaLatencia.avisoObservadoresSilenciosos(zonas, modelos));
    }
}
