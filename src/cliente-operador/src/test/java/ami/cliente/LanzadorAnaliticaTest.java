package ami.cliente;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ami.cliente.falso.ServidorFalso;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LanzadorAnaliticaTest {

    private static Properties props(String... pares) {
        Properties p = Util.createProperties();
        for (int i = 0; i < pares.length; i += 2) {
            p.setProperty(pares[i], pares[i + 1]);
        }
        return p;
    }

    @Test
    void parseaLaConfiguracionYTomaLaClaveDelEntorno() {
        Properties p = props("Lanzador.Usuario", "analista01", "Lanzador.Clave", "respaldo", "Lanzador.MesDesde", "2",
                "Lanzador.MesHasta", "5", "Lanzador.Transformadores", "T-1, T-2", "Lanzador.Trabajadores", "4");
        var c = LanzadorAnalitica.Configuracion.desde(p, nombre -> "desdeEntorno");
        assertEquals("desdeEntorno", c.clave());
        assertEquals(2, c.mesDesde());
        assertEquals(5, c.mesHasta());
        assertEquals(List.of("T-1", "T-2"), List.of(c.transformadores()));
        assertEquals(4, c.trabajadores());
        assertEquals("respaldo", LanzadorAnalitica.Configuracion.desde(p, nombre -> null).clave());
        // por defecto: todos los meses, todos los transformadores, un trabajador
        var d = LanzadorAnalitica.Configuracion.desde(props("Lanzador.Usuario", "u", "Lanzador.Clave", "k"), n -> null);
        assertEquals(1, d.mesDesde());
        assertEquals(12, d.mesHasta());
        assertEquals(0, d.transformadores().length);
        assertEquals(1, d.trabajadores());
    }

    @Test
    void rechazaConfiguracionIncompleta() {
        assertThrows(IllegalArgumentException.class,
                () -> LanzadorAnalitica.Configuracion.desde(props("Lanzador.Clave", "k"), n -> null));
        assertThrows(IllegalArgumentException.class,
                () -> LanzadorAnalitica.Configuracion.desde(props("Lanzador.Usuario", "u"), n -> null));
        assertThrows(IllegalArgumentException.class, () -> LanzadorAnalitica.Configuracion.desde(
                props("Lanzador.Usuario", "u", "Lanzador.Clave", "k", "Lanzador.MesDesde", "6", "Lanzador.MesHasta", "3"), n -> null));
    }

    @Test
    void extremoAExtremoContraServidorFalsoYEscribeElCsv(@TempDir Path tmp) throws Exception {
        try (ServidorFalso servidor = new ServidorFalso("tcp -h 127.0.0.1 -p 0")) {
            Properties p = props("Cliente.Modo", "directo", "Sesion.Proxy", servidor.proxy("GestorSesion"),
                    "Analitica.Proxy", servidor.proxy("ServicioAnalitica"), "Lanzador.Usuario", "analista01",
                    "Lanzador.Clave", "analista01", "Lanzador.MesDesde", "1", "Lanzador.MesHasta", "2",
                    "Lanzador.Trabajadores", "3", "Lanzador.Etiqueta", "prueba", "Ami.ResultadosCarpeta", tmp.toString());
            var cfg = LanzadorAnalitica.Configuracion.desde(p, n -> null);
            var resumen = LanzadorAnalitica.ejecutar(p, cfg);
            assertEquals("falsa-1", resumen.resultado().idCorrida);
            assertEquals(4, resumen.resultado().porCircuito.length);
            assertTrue(resumen.paredMs() >= 250, "debe incluir la espera de 300 ms del servicio");
            assertTrue(resumen.texto().contains("tareas reasignadas: 0"));
            Path csv = LanzadorAnalitica.escribirCsv(cfg, resumen);
            LanzadorAnalitica.escribirCsv(cfg, resumen);
            List<String> filas = Files.readAllLines(csv);
            assertEquals(3, filas.size());   // cabecera + dos corridas
            assertTrue(filas.get(1).contains(",prueba,falsa-1,servidor-falso,3,1,2,"));
        }
    }
}
