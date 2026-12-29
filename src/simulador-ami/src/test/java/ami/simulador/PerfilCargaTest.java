package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PerfilCargaTest {
    @Test void integraRafagaYTramosParciales() {
        var p = PerfilCarga.parsear("60:10,600:121,120:10");
        assertEquals(2420, p.ticksEsperados(1));
        assertEquals(20, p.ticksEsperados(60.0));
        assertEquals(24.033333333, p.ticksEsperados(61.0), 1e-8);
        assertEquals(121, p.factorEn(60));
        assertTrue(p.terminado(780));
        assertEquals(30_000_000_000L, PerfilCarga.constante(1).periodoNs(0));
    }
    @Test void rechazaValoresNoFinitosYTramosInvalidos() {
        for (String s : new String[]{"1:NaN", "Infinity:1", "0:1", "1:-2", "a:2", "1:2,"})
            assertThrows(IllegalArgumentException.class, () -> PerfilCarga.parsear(s), s);
        assertThrows(IllegalArgumentException.class, () -> PerfilCarga.constante(Double.POSITIVE_INFINITY));
    }
}
