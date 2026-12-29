package ami.comun.eventos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import org.junit.jupiter.api.Test;

class PriorizadorEventosTest {

    private final CodigosEvento codigos = new CodigosEvento();
    private final PriorizadorEventos priorizador = new PriorizadorEventos(codigos);

    @Test
    void prioridades() {
        assertEquals(1, priorizador.prioridad("LAST_GASP"));
        assertEquals(1, priorizador.prioridad("TAMPER"));
        assertEquals(1, priorizador.prioridad("FRAUD"));
        assertEquals(2, priorizador.prioridad("OVERLOAD"));
        assertEquals(3, priorizador.prioridad("VOLTAGE_SAG"));
        assertEquals(3, priorizador.prioridad("CODIGO_NUEVO"));
    }

    @Test
    void criticosSonCorteYFraude() {
        assertTrue(priorizador.esCritico("LAST_GASP"));
        assertTrue(priorizador.esCritico("FRAUD"));
        assertTrue(priorizador.esCritico("TAMPER"));
        assertFalse(priorizador.esCritico("OVERLOAD"));
        assertFalse(priorizador.esCritico("VOLTAGE_SAG"));
        assertFalse(priorizador.esCritico("NORMAL"));
        assertFalse(priorizador.esCritico("DESCONOCIDO_X"));
    }

    @Test
    void asignarPonePrioridadEnElEvento() {
        EventoRed e = new CategorizadorEventos(codigos)
                .categorizar(new Lectura("SM-1", "T-1", 5L, 1, 1, 1, "LAST_GASP", 9L)).get();
        assertEquals(0, e.prioridad);
        EventoRed p = priorizador.asignar(e);
        assertEquals(1, p.prioridad);
        assertEquals("CORTE", p.categoria);
        assertEquals(9L, p.tsEmision);
    }
}
