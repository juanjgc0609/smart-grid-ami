package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.ErrorAmi;
import SmartGrid.Ingesta;
import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Util;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** (c) Corrida corta de extremo a extremo contra un servant Ingesta falso en un puerto libre. */
class SimuladorExtremoAExtremoTest {

    /** Servant falso: cuenta lo que le llega. */
    private static final class IngestaFalsa implements Ingesta {
        final AtomicLong recibidas = new AtomicLong();
        final AtomicLong conLastGasp = new AtomicLong();
        final AtomicLong sinMarcaDeEmision = new AtomicLong();

        @Override
        public int recibirLote(String idCorrida, Lectura[] lote, Current current) throws ErrorAmi {
            for (Lectura l : lote) {
                recibidas.incrementAndGet();
                if ("LAST_GASP".equals(l.codigoEvento)) {
                    conLastGasp.incrementAndGet();
                }
                if (l.tsEmision <= 0) {
                    sinMarcaDeEmision.incrementAndGet();
                }
            }
            return lote.length;
        }
    }

    @BeforeAll
    static void requerirMuestra() {
        MuestraM1.requerir();
    }

    @Test
    void replayLoRecibidoCoincideConLoQueReportaElRegistro(@TempDir Path tmp) throws Exception {
        corrida("replay", tmp);
    }

    @Test
    void sinteticoLoRecibidoCoincideConLoQueReportaElRegistro(@TempDir Path tmp) throws Exception {
        corrida("sintetico", tmp);
    }

    private void corrida(String modo, Path tmp) throws Exception {
        IngestaFalsa servant = new IngestaFalsa();
        Communicator servidor = Util.initialize();
        Communicator cliente = Util.initialize();
        try {
            ObjectAdapter adaptador = servidor.createObjectAdapterWithEndpoints("Falso", "tcp -h 127.0.0.1 -p 0");
            adaptador.add(servant, Util.stringToIdentity("Ingesta"));
            adaptador.activate();
            String proxy = servidor.proxyToString(adaptador.createProxy(Util.stringToIdentity("Ingesta")));

            Map<String, String> p = new HashMap<>();
            p.put("Simulador.Modo", modo);
            p.put("Simulador.Destino", "monolito");
            p.put("Simulador.Transformadores", "2");
            p.put("Simulador.Desde", "2025-01-31");
            p.put("Simulador.Hasta", "2025-01-31 00:10:00");       // 19 ticks: 00:00:30 ... 00:09:30
            p.put("Simulador.Factor", "3000");                      // un tick cada 10 ms
            p.put("Simulador.ProbCritico", "0.2");
            p.put("Simulador.CodigosCriticos", "LAST_GASP");
            p.put("Simulador.Semilla", "99");
            p.put("Simulador.IdCorrida", "prueba-" + modo);
            p.put("Dataset.Carpeta", MuestraM1.CARPETA.toString());
            p.put("Indice.Carpeta", MuestraM1.INDICE.toString());
            p.put("Ingesta.Proxy", proxy);
            p.put("Resultados.Carpeta", tmp.toString());
            ConfigSimulador cfg = ConfigSimulador.desde(p);

            Simulador sim = Simulador.crear(cfg, cliente, new CodigosEvento());
            sim.ejecutar();
            sim.terminar();

            long esperadas = 2L * 9 * 19;                           // 2 transformadores x 9 dispositivos x 19 ticks
            assertEquals(esperadas, servant.recibidas.get(), "lo que recibio el servidor");
            assertEquals(servant.recibidas.get(), sim.registro().enviados(), "enviados del registro = recibidos");
            assertEquals(servant.recibidas.get(), sim.registro().aceptados(), "aceptados del registro = recibidos");
            assertEquals(0, sim.registro().perdidos());
            assertEquals(0, servant.sinMarcaDeEmision.get(), "toda lectura sale con marca de emision");
            assertTrue(sim.inyecciones().cantidad() > 0, "con p=0.2 debe haber inyecciones");
            assertEquals(sim.inyecciones().cantidad(), servant.conLastGasp.get(), "cada evento inyectado llego");
            assertEquals(sim.inyecciones().cantidad(), sim.registro().criticosInyectados());
            assertTrue(tmp.resolve("resumen_prueba-" + modo + ".csv").toFile().exists());
            assertTrue(tmp.resolve("inyecciones_prueba-" + modo + ".csv").toFile().exists());
        } finally {
            cliente.destroy();
            servidor.destroy();
        }
    }
}
