package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.ErrorAmi;
import SmartGrid.Ingesta;
import SmartGrid.ReceptorConfiable;
import SmartGrid.RegistroServicios;
import SmartGrid.SenalCritica;
import SmartGrid.ServicioNoDisponible;
import ami.comun.eventos.CodigosEvento;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Util;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reliable Messaging de extremo a extremo con Ice en el mismo proceso: un RegistroServicios falso entrega el proxy
 * de la ingesta y del ReceptorConfiable (que deduplica por idMensaje, como el real). Topologia temporal: no
 * depende de la muestra externa ni de PostgreSQL.
 */
class ReliableMessagingExtremoAExtremoTest {
    private static final String CORRIDA = "rm-e2e";

    /** RMD falso: valida el id como el receptor real, deduplica y confirma todo lo valido. */
    private static final class ReceptorFalso implements ReceptorConfiable {
        final Set<String> distintos = ConcurrentHashMap.newKeySet();
        final AtomicInteger entregas = new AtomicInteger();    // senales recibidas contando repeticiones
        final AtomicInteger invalidas = new AtomicInteger();

        @Override
        public String[] entregar(String idCorrida, SenalCritica[] senales, Current current) throws ErrorAmi {
            java.util.List<String> acuse = new java.util.ArrayList<>();
            for (SenalCritica s : senales) {
                entregas.incrementAndGet();
                boolean valida = s.seq > 0 && s.origenId != null && !s.origenId.isBlank() && !s.origenId.contains("|")
                        && s.idMensaje.equals(idCorrida + "-" + s.origenId + "-" + s.seq);
                if (!valida) { invalidas.incrementAndGet(); }
                else { distintos.add(s.idMensaje); }
                acuse.add(s.idMensaje);
            }
            return acuse.toArray(new String[0]);
        }
    }

    private Map<String, String> propiedades(Path tmp, String registroProxy) throws Exception {
        Files.writeString(tmp.resolve("circuitos.csv"), "id,nombre,subestacion,zona,tension\nC-1,Circuito,S-1,Z-1,13.2\n");
        Files.writeString(tmp.resolve("transformadores.csv"), "id,circuito,macro,capacidad,lat,lon,barrio\nT-1,C-1,MEDIDA-CABECERA,50,0,0,Barrio\n");
        Files.writeString(tmp.resolve("medidores.csv"), "id,transformador,tipo,lat,lon,estrato\nSM-1,T-1,Residencial,0,0,2\nSM-2,T-1,Residencial,0,0,2\n");
        Map<String, String> p = new HashMap<>(Map.of("Simulador.Modo", "sintetico", "Simulador.Destino", "distribuida",
                "Dataset.Carpeta", tmp.toString(), "Registro.Proxy", registroProxy, "Resultados.Carpeta", tmp.toString(),
                "Simulador.IdCorrida", CORRIDA, "Simulador.Hasta", "2025-01-01 00:10:00", "Simulador.Factor", "3000",
                "Simulador.ProbCritico", "1"));
        p.put("Simulador.Outbox", tmp.resolve("outbox").toString());
        p.put("Simulador.ReintentoMs", "20");
        p.put("Simulador.CierreConfiableMs", "20000");
        return p;
    }

    private void corrida(Path tmp, String perdida, String perderAck) throws Exception {
        ReceptorFalso receptor = new ReceptorFalso();
        AtomicInteger normales = new AtomicInteger();
        try (Communicator servidor = Util.initialize(); Communicator cliente = Util.initialize()) {
            ObjectAdapter a = servidor.createObjectAdapterWithEndpoints("PruebaRM", "tcp -h 127.0.0.1 -p 0");
            a.add((Ingesta) (id, lote, current) -> { normales.addAndGet(lote.length); return lote.length; },
                    Util.stringToIdentity("Ingesta"));
            a.add(receptor, Util.stringToIdentity("ReceptorConfiable"));
            a.add(new RegistroServicios() {
                @Override public void registrar(String tipo, String id, ObjectPrx s, Current c) { }
                @Override public void retirar(String tipo, String id, Current c) { }
                @Override public ObjectPrx localizar(String tipo, Current c) throws ServicioNoDisponible {
                    return a.createProxy(Util.stringToIdentity(tipo));
                }
                @Override public ObjectPrx[] localizarTodos(String tipo, Current c) { return new ObjectPrx[0]; }
            }, Util.stringToIdentity("RegistroServicios"));
            a.activate();
            String registro = a.createProxy(Util.stringToIdentity("RegistroServicios")).toString();

            var p = propiedades(tmp, registro);
            p.put("Fallos.Perdida", perdida);
            p.put("Fallos.PerderAck", perderAck);
            Simulador sim = Simulador.crear(ConfigSimulador.desde(p), cliente, new CodigosEvento());
            try { sim.ejecutar(); } finally { sim.terminar(); }

            // Precondicion: la corrida termina porque se agotan los datos (Simulador.Hasta, sin DuracionSeg). Si se
            // cortara a mitad de un tick podria haber criticas inyectadas que no llegaron a emitirse, y la
            // comparacion inyecciones = emitidas dejaria de valer.
            long emitidas = sim.inyecciones().cantidad();
            assertTrue(emitidas > 0, "ProbCritico=1 debe inyectar criticas");
            // cada critica llego al menos una vez: ids distintos recibidos = criticas emitidas
            assertEquals(emitidas, receptor.distintos.size());
            assertEquals(0, receptor.invalidas.get(), "todos los ids cumplen la validacion del receptor");
            assertTrue(receptor.entregas.get() >= emitidas);

            // una fila CONFIRMADO por critica, sin filas duplicadas
            List<String> filas = Files.readAllLines(tmp.resolve("criticas_" + CORRIDA + ".csv"));
            assertEquals(emitidas + 1, filas.size());
            assertTrue(filas.get(0).startsWith("seq,meterId,transformerId,tsMedicion,tsEmision,codigo,codigo_original,origen,resultado,latencia_ms,intentos"));
            Set<String> claves = new java.util.HashSet<>();
            for (String f : filas.subList(1, filas.size())) {
                String[] c = f.split(",", -1);
                assertEquals("CONFIRMADO", c[8], f);
                assertTrue(Integer.parseInt(c[10]) >= 1);
                assertTrue(Long.parseLong(c[9]) >= 0, "latencia_ms = acuse - tsEmision");
                assertTrue(claves.add(c[1] + "-" + c[0]), "una sola fila por (medidor, seq)");
                assertTrue(receptor.distintos.contains(CORRIDA + "-" + c[1] + "-" + c[0]));
            }
            assertEquals(emitidas, sim.registro().criticasConfirmadas());
            assertEquals(0, sim.registro().criticasSinConfirmar());
            String resumen = Files.readAllLines(tmp.resolve("resumen_" + CORRIDA + ".csv")).get(1);
            assertTrue(resumen.contains("," + emitidas + ","), "el resumen cuenta las criticas emitidas");
            assertTrue(normales.get() > 0, "las lecturas normales siguen por recibirLote");
            // confirmadas = nada pendiente en disco
            try (var archivos = Files.list(tmp.resolve("outbox").resolve(CORRIDA))) {
                assertFalse(archivos.anyMatch(f -> f.getFileName().toString().endsWith(".msg")));
            }
            if (!perdida.equals("0") || !perderAck.equals("0")) {
                assertTrue(sim.registro().criticasReintentos() > 0, "con perdidas debe haber reintentos");
            }
        }
    }

    @Test
    void sinFallosCadaCriticaSeConfirmaUnaVez(@TempDir Path tmp) throws Exception {
        corrida(tmp, "0", "0");
    }

    @Test
    void conPerdidaDeEnvioYDeAcuseCadaCriticaLlegaYSeConfirma(@TempDir Path tmp) throws Exception {
        corrida(tmp, "0.3", "0.4");
    }
}
