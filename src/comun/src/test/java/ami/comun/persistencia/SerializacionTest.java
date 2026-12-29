package ami.comun.persistencia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.Lectura;
import org.junit.jupiter.api.Test;

class SerializacionTest {

    @Test
    void ida_y_vuelta() {
        Lectura l = new Lectura("SM-0001", "T-101", 1735689630000L, 119.6, 0.863, 4411.13, "VOLTAGE_SAG", 1735689631234L);
        String texto = SerializadorLectura.serializar(l);
        assertEquals("SM-0001|T-101|1735689630000|119.6|0.863|4411.13|VOLTAGE_SAG|1735689631234", texto);
        assertEquals(l, SerializadorLectura.deserializar(texto));
    }

    @Test
    void conservaDoblesSinPerdida() {
        Lectura l = new Lectura("a", "b", 1, 0.1 + 0.2, 1e-9, 123456789.123456789, "NORMAL", 2);
        assertEquals(l, SerializadorLectura.deserializar(SerializadorLectura.serializar(l)));
    }

    @Test
    void camposFaltantesFallan() {
        assertThrows(IllegalArgumentException.class, () -> SerializadorLectura.deserializar("a|b|1"));
    }

    @Test
    void numeroInvalidoFalla() {
        assertThrows(IllegalArgumentException.class, () -> SerializadorLectura.deserializar("a|b|x|1|1|1|NORMAL|1"));
    }

    @Test
    void separadorEnUnIdFalla() {
        Lectura l = new Lectura("a|b", "T", 1, 1, 1, 1, "NORMAL", 1);
        assertThrows(IllegalArgumentException.class, () -> SerializadorLectura.serializar(l));
    }

    @Test
    void motivoInvalidoDetectaNuloYSeparador() {
        assertEquals(null, SerializadorLectura.motivoInvalido(new Lectura("a", "T", 1, 1, 1, 1, "NORMAL", 1)));
        assertEquals("lectura nula", SerializadorLectura.motivoInvalido(null));
        Lectura sinId = new Lectura("a", "T", 1, 1, 1, 1, "NORMAL", 1);
        sinId.meterId = null;
        assertNotNull(SerializadorLectura.motivoInvalido(sinId));
        assertNotNull(SerializadorLectura.motivoInvalido(new Lectura("a", "T|2", 1, 1, 1, 1, "NORMAL", 1)));
        assertNotNull(SerializadorLectura.motivoInvalido(new Lectura("a", "T", 1, 1, 1, 1, "A|B", 1)));
    }

    @Test
    void conReescrituraDeLotesSoloSeAnadeUnaVez() {
        assertEquals("jdbc:postgresql://h:5432/bd?reWriteBatchedInserts=true",
                ConexionBD.conReescrituraDeLotes("jdbc:postgresql://h:5432/bd"));
        assertEquals("jdbc:postgresql://h:5432/bd?ssl=false&reWriteBatchedInserts=true",
                ConexionBD.conReescrituraDeLotes("jdbc:postgresql://h:5432/bd?ssl=false"));
        assertEquals("jdbc:postgresql://h/bd?reWriteBatchedInserts=false",
                ConexionBD.conReescrituraDeLotes("jdbc:postgresql://h/bd?reWriteBatchedInserts=false"));
        assertEquals("jdbc:postgresql://h/bd?reWriteBatchedInserts=true",
                new ConexionBD("jdbc:postgresql://h/bd", "u").url());
    }
}
