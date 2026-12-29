package ami.comun.eventos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CategorizadorEventosTest {

    private final CategorizadorEventos categorizador = new CategorizadorEventos(new CodigosEvento());

    private static Lectura lectura(String codigo) {
        return new Lectura("SM-0001", "T-101", 1000L, 119.0, 1.0, 10.0, codigo, 77L);
    }

    @Test
    void normalNoEsEvento() {
        assertFalse(categorizador.categorizar(lectura("NORMAL")).isPresent());
    }

    @Test
    void voltageSagEsCaidaDeTension() {
        Optional<EventoRed> e = categorizador.categorizar(lectura("VOLTAGE_SAG"));
        assertTrue(e.isPresent());
        assertEquals("CAIDA_TENSION", e.get().categoria);
        assertEquals("SM-0001", e.get().meterId);
        assertEquals("T-101", e.get().transformerId);
        assertEquals(1000L, e.get().tsMedicion);
        assertEquals(77L, e.get().tsEmision);
        assertEquals("", e.get().idMensaje);
    }

    @Test
    void codigoDesconocidoSiEsEvento() {
        Optional<EventoRed> e = categorizador.categorizar(lectura("RARO"));
        assertTrue(e.isPresent());
        assertEquals("DESCONOCIDO", e.get().categoria);
    }

    @Test
    void conservaElIdMensaje() {
        assertEquals("sim-1-5", categorizador.categorizar(lectura("LAST_GASP"), "sim-1-5").get().idMensaje);
    }

    @Test
    void loteDescartaNormales() {
        List<EventoRed> eventos = categorizador.categorizarLote(
                new Lectura[] {lectura("NORMAL"), lectura("OVERLOAD"), lectura("NORMAL"), lectura("TAMPER")});
        assertEquals(2, eventos.size());
        assertEquals("SOBRECARGA", eventos.get(0).categoria);
        assertEquals("FRAUDE", eventos.get(1).categoria);
    }
}
