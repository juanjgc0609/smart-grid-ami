package ami.comun.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Casos limite del ParserLinea: negativos, enteros, campos vacios, numero de campos, mes y anio. */
class ParserLineaTest {

    private static final String BASE = "SM-0001,T-101,2025-01-01 00:00:30,";

    @Test
    void aceptaNegativosYEnterosSinPunto() {
        ParserLinea p = new ParserLinea();
        p.parsear(BASE + "-119.6,-0.5,-3,NORMAL");
        assertEquals(-119.6, p.voltajeRms());
        assertEquals(-0.5, p.potenciaActivaKw());
        assertEquals(-3.0, p.energiaAcumuladaKwh());

        p.parsear(BASE + "120,5,100,NORMAL");                    // enteros sin punto decimal
        assertEquals(120.0, p.voltajeRms());
        assertEquals(5.0, p.potenciaActivaKw());
        assertEquals(100.0, p.energiaAcumuladaKwh());
    }

    @Test
    void numeroVacioOSoloPuntoFallaConLaLineaEnElMensaje() {
        ParserLinea p = new ParserLinea();
        p.parsear(BASE + ",5,100,NORMAL");                       // voltaje vacio: la linea tiene 7 campos
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, p::voltajeRms);
        assertTrue(e.getMessage().contains("SM-0001"));
        p.parsear(BASE + ".,5,100,NORMAL");
        assertThrows(IllegalArgumentException.class, p::voltajeRms);
    }

    @Test
    void identificadoresYCodigoVaciosSeLeenComoTextoVacio() {
        ParserLinea p = new ParserLinea();
        p.parsear(",T-101,2025-01-01 00:00:30,120.0,5.0,100.0,");
        assertEquals("", p.meterId());
        assertEquals("", p.codigoEvento());
        assertEquals("T-101", p.transformerId());
    }

    @Test
    void seisCamposFalla() {
        ParserLinea p = new ParserLinea();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> p.parsear("SM-0001,T-101,2025-01-01 00:00:30,119.6,0.863,4411.13"));
        assertTrue(e.getMessage().contains("no tiene 7"));
    }

    @Test
    void ochoCamposFalla() {
        ParserLinea p = new ParserLinea();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> p.parsear(BASE + "119.6,0.863,4411.13,NORMAL,extra"));
        assertTrue(e.getMessage().contains("mas de 7"));
    }

    @Test
    void mesFueraDeRangoFalla() {
        ParserLinea p = new ParserLinea();
        p.parsear("SM-0001,T-101,2025-13-01 00:00:30,1,1,1,NORMAL");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, p::mes);
        assertTrue(e.getMessage().contains("mes"));
        assertThrows(IllegalArgumentException.class, p::tsMs);
        p.parsear("SM-0001,T-101,2025-00-01 00:00:30,1,1,1,NORMAL");
        assertThrows(IllegalArgumentException.class, p::mes);
    }

    @Test
    void anioDistintoDelDatasetFallaSalvoQueSeConfigure() {
        String linea = "SM-0001,T-101,2026-01-01 00:00:30,1,1,1,NORMAL";
        ParserLinea p = new ParserLinea();                       // por defecto 2025
        p.parsear(linea);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, p::mes);
        assertTrue(e.getMessage().contains("2026"));

        ParserLinea de2026 = new ParserLinea(2026);
        de2026.parsear(linea);
        assertEquals(1, de2026.mes());
    }

    @Test
    void timestampMalFormadoFalla() {
        ParserLinea p = new ParserLinea();
        p.parsear("SM-0001,T-101,2025/01/01 00:00:30,1,1,1,NORMAL");
        assertThrows(IllegalArgumentException.class, p::mes);
        p.parsear("SM-0001,T-101,2025-01-01T00:00:30,1,1,1,NORMAL");
        assertThrows(IllegalArgumentException.class, p::tsMs);
    }
}
