package ami.comun.persistencia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ConsultaSqlMainTest {

    @Test
    void unaCeldaSimpleNoLlevaComillas() {
        assertEquals("T-101", ConsultaSqlMain.celda("T-101"));
        assertEquals("12.5", ConsultaSqlMain.celda("12.5"));
    }

    @Test
    void nullSeEscribeVacio() {
        assertEquals("", ConsultaSqlMain.celda(null));
    }

    @Test
    void comaComillasYSaltosSeEncierranEntreComillas() {
        assertEquals("\"a,b\"", ConsultaSqlMain.celda("a,b"));
        assertEquals("\"di \"\"hola\"\"\"", ConsultaSqlMain.celda("di \"hola\""));
        assertEquals("\"x\ny\"", ConsultaSqlMain.celda("x\ny"));
    }

    @Test
    void laFilaUneLasCeldasConComaYTerminaEnSaltoDeLinea() {
        assertEquals("c1,,\"a,b\"\n", ConsultaSqlMain.fila(new String[] {"c1", null, "a,b"}));
    }

    @Test
    void aceptaSelectYWithConComentarioYPuntoYComaFinal() {
        assertEquals("select 1", ConsultaSqlMain.validarSoloLectura("select 1"));
        assertEquals("SELECT a FROM t", ConsultaSqlMain.validarSoloLectura("-- titulo\nSELECT a FROM t; -- fin"));
        assertEquals("with x AS (SELECT 1) SELECT * FROM x",
                ConsultaSqlMain.validarSoloLectura("  with x AS (SELECT 1) SELECT * FROM x;  "));
    }

    @Test
    void rechazaDosSentenciasDeleteYVacio() {
        assertThrows(IllegalArgumentException.class, () -> ConsultaSqlMain.validarSoloLectura("SELECT 1; SELECT 2"));
        assertThrows(IllegalArgumentException.class, () -> ConsultaSqlMain.validarSoloLectura("COMMIT; DELETE FROM t"));
        assertThrows(IllegalArgumentException.class, () -> ConsultaSqlMain.validarSoloLectura("DELETE FROM t"));
        assertThrows(IllegalArgumentException.class, () -> ConsultaSqlMain.validarSoloLectura(""));
        assertThrows(IllegalArgumentException.class, () -> ConsultaSqlMain.validarSoloLectura("-- solo comentario\n;"));
    }

    @Test
    void lasConsultasDelProyectoPasanLaValidacion() throws IOException {
        Path carpeta = Path.of("sql", "consultas");
        if (!Files.isDirectory(carpeta)) {
            carpeta = Path.of("..", "sql", "consultas");   // Gradle ejecuta las pruebas desde el modulo comun
        }
        try (var archivos = Files.list(carpeta)) {
            for (Path p : archivos.filter(f -> f.toString().endsWith(".sql")).toList()) {
                String sql = Files.readString(p, StandardCharsets.UTF_8);
                ConsultaSqlMain.validarSoloLectura(sql);
            }
        }
    }

    @Test
    void laPlantillaDeRestablecimientoDe4aPasaLaValidacionTrasSustituir() throws IOException {
        Path plantilla = Path.of("sql", "consultas", "restablecimiento_4a_desde_cero.sql.plantilla");
        if (!Files.isRegularFile(plantilla)) {
            plantilla = Path.of("..").resolve(plantilla);   // Gradle ejecuta las pruebas desde el modulo comun
        }
        String sql = Files.readString(plantilla, StandardCharsets.UTF_8)
                .replace("__ID_CORRIDA__", "exp-b-r1").replace("__CERO_MS__", "1790000000000")
                .replace("__UMBRAL_MS__", "1000");
        String consulta = ConsultaSqlMain.validarSoloLectura(sql);
        assertEquals(-1, consulta.indexOf("__"));
    }
}
