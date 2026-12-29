package ami.comun.eventos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ami.comun.eventos.CodigosEvento.Categoria;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class CodigosEventoTest {

    @Test
    void valoresPorDefecto() {
        CodigosEvento c = new CodigosEvento();
        assertEquals(Categoria.NORMAL, c.categoriaDe("NORMAL"));
        assertEquals(Categoria.CAIDA_TENSION, c.categoriaDe("VOLTAGE_SAG"));
        assertEquals(Categoria.SOBRECARGA, c.categoriaDe("OVERLOAD"));
        assertEquals(Categoria.CORTE, c.categoriaDe("LAST_GASP"));
        assertEquals(Categoria.FRAUDE, c.categoriaDe("TAMPER"));
        assertEquals(Categoria.FRAUDE, c.categoriaDe("FRAUD"));
    }

    @Test
    void codigosRealesDelDatasetAnual() {
        CodigosEvento c = new CodigosEvento();
        assertEquals(Categoria.FRAUDE, c.categoriaDe("TAMPER_ALARM"));
        assertTrue(c.categoriaDe("TAMPER_ALARM").esCritico);
        assertFalse(c.categoriaDe("VOLTAGE_SAG").esCritico);
        assertTrue(c.codigosCriticos().contains("TAMPER_ALARM"));
        assertFalse(c.codigosCriticos().contains("VOLTAGE_SAG"));
    }

    @Test
    void codigoDesconocidoNoSeDescarta() {
        CodigosEvento c = new CodigosEvento();
        assertEquals(Categoria.DESCONOCIDO, c.categoriaDe("ALGO_NUEVO"));
        assertEquals(Categoria.DESCONOCIDO, c.categoriaDe(null));
    }

    @Test
    void ignoraMayusculasYEspacios() {
        assertEquals(Categoria.CORTE, new CodigosEvento().categoriaDe(" last_gasp "));
    }

    @Test
    void laConfiguracionAgregaYSobrescribe() {
        Properties p = new Properties();
        p.setProperty("Eventos.VOLTAGE_SWELL", "CAIDA_TENSION");
        p.setProperty("Eventos.OVERLOAD", "corte");
        CodigosEvento c = new CodigosEvento(p);
        assertEquals(Categoria.CAIDA_TENSION, c.categoriaDe("VOLTAGE_SWELL"));
        assertEquals(Categoria.CORTE, c.categoriaDe("OVERLOAD"));
        assertEquals(Categoria.FRAUDE, c.categoriaDe("FRAUD")); // lo demas queda por defecto
    }

    @Test
    void categoriaInvalidaEnConfiguracionFalla() {
        Properties p = new Properties();
        p.setProperty("Eventos.X", "NO_EXISTE");
        assertThrows(IllegalArgumentException.class, () -> new CodigosEvento(p));
    }

    @Test
    void elErrorDeUnaCategoriaMalEscritaDiceCualYCuales() {
        Properties p = new Properties();
        p.setProperty("Eventos.VOLTAGE_SWELL", "CAIDA_TENCION");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new CodigosEvento(p));
        assertTrue(e.getMessage().contains("CAIDA_TENCION"), e.getMessage());
        assertTrue(e.getMessage().contains("Eventos.VOLTAGE_SWELL"), e.getMessage());
        assertTrue(e.getMessage().contains("CAIDA_TENSION"), e.getMessage());     // lista las validas
    }

    @Test
    void cadaCategoriaLlevaSuPrioridadGravedadYCriticidad() {
        assertEquals(1, Categoria.CORTE.prioridad);
        assertEquals(1, Categoria.FRAUDE.prioridad);
        assertEquals(2, Categoria.SOBRECARGA.prioridad);
        assertEquals(3, Categoria.CAIDA_TENSION.prioridad);
        assertEquals(3, Categoria.DESCONOCIDO.prioridad);
        assertEquals(4, Categoria.NORMAL.prioridad);
        assertTrue(Categoria.CORTE.esCritico && Categoria.FRAUDE.esCritico);
        assertFalse(Categoria.SOBRECARGA.esCritico || Categoria.CAIDA_TENSION.esCritico
                || Categoria.DESCONOCIDO.esCritico || Categoria.NORMAL.esCritico);
        assertTrue(Categoria.CORTE.gravedad > Categoria.FRAUDE.gravedad);
        assertTrue(Categoria.FRAUDE.gravedad > Categoria.SOBRECARGA.gravedad);
        assertEquals(0, Categoria.NORMAL.gravedad);
    }
}
