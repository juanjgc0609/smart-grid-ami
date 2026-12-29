package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.Ingesta;
import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Util;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Terminal portatil y alertas de extremo a extremo (Simulador real, servant Ingesta falso, modo sintetico). */
class SimuladorTerminalPortatilTest {
    private final List<Lectura> recibidas = new CopyOnWriteArrayList<>();

    /** Corre 2 transformadores x 19 ticks y devuelve el Simulador ya terminado. */
    private Simulador correr(Path tmp, String id, Map<String, String> extra) throws Exception {
        Communicator servidor = Util.initialize();
        Communicator cliente = Util.initialize();
        try {
            ObjectAdapter adaptador = servidor.createObjectAdapterWithEndpoints("Falso", "tcp -h 127.0.0.1 -p 0");
            adaptador.add((Ingesta) (corrida, lote, current) -> { recibidas.addAll(List.of(lote)); return lote.length; },
                    Util.stringToIdentity("Ingesta"));
            adaptador.activate();
            Map<String, String> p = new HashMap<>();
            p.put("Simulador.Modo", "sintetico");
            p.put("Simulador.Destino", "monolito");
            p.put("Simulador.Transformadores", "2");
            p.put("Simulador.Desde", "2025-01-31");
            p.put("Simulador.Hasta", "2025-01-31 00:10:00");       // 19 ticks
            p.put("Simulador.Factor", "3000");
            p.put("Simulador.Semilla", "99");
            p.put("Simulador.IdCorrida", id);
            p.put("Dataset.Carpeta", MuestraM1.CARPETA.toString());
            p.put("Indice.Carpeta", MuestraM1.INDICE.toString());
            p.put("Ingesta.Proxy", servidor.proxyToString(adaptador.createProxy(Util.stringToIdentity("Ingesta"))));
            p.put("Resultados.Carpeta", tmp.toString());
            p.putAll(extra);
            Simulador sim = Simulador.crear(ConfigSimulador.desde(p), cliente, new CodigosEvento());
            sim.ejecutar();
            sim.terminar();
            return sim;
        } finally {
            cliente.destroy();
            servidor.destroy();
        }
    }

    @Test void terminalesEmitenSegunCadenciaYNoContaminanElSorteo(@TempDir Path tmp) throws Exception {
        Simulador sim = correr(tmp, "tp", Map.of("Simulador.TerminalesCampo", "2", "Simulador.TerminalCadenciaTicks", "5"));
        long tp = recibidas.stream().filter(l -> l.meterId.startsWith("TP-")).count();
        assertEquals(2 * 4, tp, "19 ticks con cadencia 5: ticks 0, 5, 10 y 15 por cada uno de los 2 TP");
        assertEquals(tp, sim.registro().lecturasTerminal());
        assertEquals(2L * 9 * 19 + tp, sim.registro().enviados());
        assertEquals(recibidas.size(), sim.registro().enviados());
        assertTrue(Files.readAllLines(tmp.resolve("resumen_tp.csv")).get(0).endsWith(",lecturas_terminal"));
    }

    @Test void terminalesCampoNoPuedeSuperarLaSeleccion(@TempDir Path tmp) {
        var e = assertThrows(IllegalArgumentException.class,
                () -> correr(tmp, "tp-exceso", Map.of("Simulador.TerminalesCampo", "3")));
        assertTrue(e.getMessage().contains("Simulador.TerminalesCampo"));
    }

    @Test void mismaSemillaMismasInyeccionesConYSinTerminales(@TempDir Path tmp) throws Exception {
        Map<String, String> azar = Map.of("Simulador.ProbCritico", "0.2", "Simulador.CodigosCriticos", "LAST_GASP");
        correr(tmp, "sin-tp", azar);
        Map<String, String> conTp = new HashMap<>(azar);
        conTp.put("Simulador.TerminalesCampo", "2"); conTp.put("Simulador.TerminalCadenciaTicks", "3");
        correr(tmp, "con-tp", conTp);
        var a = inyecciones(tmp.resolve("inyecciones_sin-tp.csv"));
        var b = inyecciones(tmp.resolve("inyecciones_con-tp.csv"));
        assertFalse(a.isEmpty());
        assertEquals(a, b);
        assertTrue(b.stream().noneMatch(f -> f.startsWith("TP-")), "el TP no entra al sorteo aleatorio");
    }

    /** meter_id, ts_medicion y codigo de cada inyeccion, ordenados (el orden de las filas depende de los hilos). */
    private static List<String> inyecciones(Path csv) throws Exception {
        return Files.readAllLines(csv).stream().skip(1).map(f -> f.split(",", -1))
                .map(c -> c[4] + "," + c[3] + "," + c[7]).sorted().toList();
    }

    @Test void unCriticoYUnaAlertaProgramadosCuentanDosInyeccionesYUnaCritica(@TempDir Path tmp) throws Exception {
        Path programados = tmp.resolve("programados.csv");
        Files.writeString(programados, "segundo,meter_id,codigo_evento\n0,SM-0001,LAST_GASP\n0,SM-0002,OVERLOAD\n");
        Simulador sim = correr(tmp, "prog", Map.of("Simulador.EventosProgramados", programados.toString()));
        assertEquals(2, sim.inyecciones().cantidad());
        assertEquals(1, sim.registro().criticosInyectados());
        assertEquals(3, Files.readAllLines(tmp.resolve("inyecciones_prog.csv")).size(), "cabecera y 2 filas");
        assertTrue(recibidas.stream().anyMatch(l -> l.codigoEvento.equals("LAST_GASP")));
        assertTrue(recibidas.stream().anyMatch(l -> l.codigoEvento.equals("OVERLOAD")));
    }

    @Test void programadoRechazaNormalYDesconocido(@TempDir Path tmp) throws Exception {
        for (String codigo : new String[]{"NORMAL", "INVENTADO"}) {
            Path programados = tmp.resolve("p-" + codigo + ".csv");
            Files.writeString(programados, "segundo,meter_id,codigo_evento\n0,SM-0001," + codigo + "\n");
            assertThrows(IllegalArgumentException.class,
                    () -> correr(tmp, "rech", Map.of("Simulador.EventosProgramados", programados.toString())), codigo);
        }
    }
}
