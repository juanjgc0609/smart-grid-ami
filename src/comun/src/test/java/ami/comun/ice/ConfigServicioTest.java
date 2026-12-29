package ami.comun.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zeroc.Ice.Properties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigServicioTest {

    @TempDir
    Path carpeta;

    private Path cfg(String contenido) throws Exception {
        Path f = carpeta.resolve("prueba.cfg");
        Files.write(f, contenido.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    @Test
    void leeElCfgYLasSobrescriturasDeLaLineaDeComandos() throws Exception {
        Path f = cfg("Ami.Uno=1\nAmi.Dos=2\nPrueba.Endpoints=tcp -p 0\n");
        List<String> avisos = new ArrayList<>();
        Properties p = ConfigServicio.cargar(new String[] {f.toString(), "--Ami.Dos=22", "--Ami.Tres=3"},
                "prueba", Set.of("Ami.Uno", "Ami.Dos", "Ami.Tres"), avisos::add);
        assertEquals("1", p.getProperty("Ami.Uno"));
        assertEquals("22", p.getProperty("Ami.Dos"));            // la linea de comandos gana
        assertEquals("3", p.getProperty("Ami.Tres"));
        assertEquals("tcp -p 0", p.getProperty("Prueba.Endpoints"));
        assertTrue(avisos.isEmpty(), "no debe avisar de nada: " + avisos);
    }

    @Test
    void avisaDePropiedadesYArgumentosDesconocidosSinFallar() throws Exception {
        Path f = cfg("Ami.Uno=1\nAmi.Typo=9\nBd.Raro=x\nAmi.ResumenSeg=5\n");
        List<String> avisos = new ArrayList<>();
        ConfigServicio.cargar(new String[] {f.toString(), "suelto"}, "prueba", Set.of("Ami.Uno"), avisos::add);
        assertEquals(3, avisos.size(), avisos.toString());
        assertTrue(avisos.stream().anyMatch(a -> a.contains("Ami.Typo")));
        assertTrue(avisos.stream().anyMatch(a -> a.contains("Bd.Raro")));
        assertTrue(avisos.stream().anyMatch(a -> a.contains("suelto")));
        // Ami.ResumenSeg es comun: no se avisa
    }

    @Test
    void sinRutaUsaConfigServicioCfgYSoloAplicaSobrescrituras() throws Exception {
        // la ruta por defecto es config/<servicio>.cfg: si no existe, Ice lanza FileException (error claro)
        boolean lanzo = false;
        try {
            ConfigServicio.cargar(new String[] {"--Ami.Uno=1"}, "no-existe-este-servicio", Set.of("Ami.Uno"), a -> { });
        } catch (com.zeroc.Ice.FileException e) {
            lanzo = true;
        }
        assertTrue(lanzo);
    }
}
