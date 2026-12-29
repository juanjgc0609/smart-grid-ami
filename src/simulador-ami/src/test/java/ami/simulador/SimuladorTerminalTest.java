package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.Ingesta;
import ami.comun.eventos.CodigosEvento;
import com.zeroc.Ice.Util;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Comprueba el armado real del lector y el cierre, con un servant ICE local. */
class SimuladorTerminalTest {
    @Test void consolaActivaInyectaYSalirCierraConCsv(@TempDir Path tmp) throws Exception {
        comprobarCorrida(tmp, true);
    }

    @Test void eofDeConsolaNoCortaLasLecturas(@TempDir Path tmp) throws Exception {
        comprobarCorrida(tmp, false);
    }

    private void comprobarCorrida(Path tmp, boolean pedirSalida) throws Exception {
        MuestraM1.requerir();
        InputStream anterior = System.in;
        var entrada = new PipedInputStream();
        var escritor = new PipedOutputStream(entrada);
        var recibida = new CountDownLatch(1);
        var tarea = Executors.newSingleThreadExecutor();
        Simulador sim = null;
        try (var servidor = Util.initialize(); var cliente = Util.initialize()) {
            var adaptador = servidor.createObjectAdapterWithEndpoints("CampoFalso", "tcp -h 127.0.0.1 -p 0");
            adaptador.add((Ingesta) (corrida, lote, current) -> {
                for (var l : lote) if (l.codigoEvento.equals("LAST_GASP")) recibida.countDown();
                return lote.length;
            }, Util.stringToIdentity("Ingesta"));
            adaptador.activate();
            Map<String, String> p = new HashMap<>(Map.of(
                    "Ingesta.Proxy", servidor.proxyToString(adaptador.createProxy(Util.stringToIdentity("Ingesta"))),
                    "Dataset.Carpeta", MuestraM1.CARPETA.toString(), "Resultados.Carpeta", tmp.toString(),
                    "Simulador.Modo", "sintetico", "Simulador.Transformadores", "1",
                    "Simulador.Terminal", "true", "Simulador.Desde", "2025-01-31",
                    "Simulador.Hasta", pedirSalida ? "2025-02-01" : "2025-01-31 00:02:00",
                    "Simulador.Factor", "3000", "Simulador.IdCorrida", "consola"));
            System.setIn(entrada);
            sim = Simulador.crear(ConfigSimulador.desde(p), cliente, new CodigosEvento());
            Simulador corrida = sim;
            if (pedirSalida) {
                escritor.write("inyectar medidor SM-0001 LAST_GASP\n".getBytes(StandardCharsets.UTF_8));
                escritor.flush();
            }
            if (!pedirSalida) escritor.close();
            Future<?> ejecucion = tarea.submit(() -> {
                try { corrida.ejecutar(); } catch (InterruptedException e) { throw new RuntimeException(e); }
            });
            if (pedirSalida) {
                assertTrue(recibida.await(5, TimeUnit.SECONDS));
                escritor.write("salir\n".getBytes(StandardCharsets.UTF_8));
                escritor.close();
            }
            ejecucion.get(5, TimeUnit.SECONDS);
            sim.terminar();
            if (pedirSalida)
                assertTrue(Files.readString(tmp.resolve("criticas_consola.csv")).contains("INYECTADO_TERMINAL"));
            assertTrue(Files.exists(tmp.resolve("resumen_consola.csv")));
            if (!pedirSalida) assertEquals(27, sim.registro().enviados(), "EOF permite los tres ticks de nueve dispositivos");
        } finally {
            if (sim != null) sim.terminar();
            escritor.close();
            entrada.close();
            System.setIn(anterior);
            tarea.shutdownNow();
        }
    }
}
