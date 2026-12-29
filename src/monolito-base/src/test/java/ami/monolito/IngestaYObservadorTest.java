package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Credencial;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.Lectura;
import SmartGrid.ObservadorEstado;
import SmartGrid.ObservadorEstadoPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prueba de integracion: un lote por ICE, guardado, cambio de estado y callback al observador. */
class IngestaYObservadorTest {

    /** Observador de prueba: deja en una cola lo que le notifican. */
    private static final class Oyente implements ObservadorEstado {
        final BlockingQueue<EstadoTransformador[]> recibidos = new LinkedBlockingQueue<>();

        @Override
        public void estadoCambiado(EstadoTransformador[] cambios, Current current) {
            recibidos.add(cambios);
        }
    }

    private static Lectura lectura(String medidor, String transformador, String codigo, long ts) {
        return new Lectura(medidor, transformador, ts, 120.0, 1.5, 1000.0, codigo, System.currentTimeMillis());
    }

    @Test
    void loteGuardaLecturasCambiaElEstadoYNotificaAlObservador(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String trafo = m.mapa.transformadores().get(0);          // T-101
            String otro = m.mapa.transformadores().get(1);
            String medidor = m.mapa.medidoresDe(trafo).get(0);
            // operador01 ve la zona del primer circuito, donde esta T-101
            Credencial cred = m.credencial("operador01");

            // 1) el cliente se suscribe con un callback propio y recibe la foto inicial (todo Normal)
            Oyente oyente = new Oyente();
            ObjectAdapter adaptadorCb = m.cliente.createObjectAdapterWithEndpoints("cb", "tcp -h 127.0.0.1");
            ObservadorEstadoPrx obs = ObservadorEstadoPrx.uncheckedCast(adaptadorCb.addWithUUID(oyente));
            adaptadorCb.activate();
            EstadoTransformador[] foto = m.estadoRed().suscribir(cred, obs);
            assertTrue(foto.length > 0);
            for (EstadoTransformador e : foto) {
                assertEquals(EstadoOperativo.Normal, e.estado);
            }

            // 2) lote de 3 lecturas: una normal, una de corte (LAST_GASP) y una invalida (sin meterId)
            long ts = 1_700_000_000_000L;
            Lectura[] lote = {
                lectura(medidor, trafo, "NORMAL", ts),
                lectura(medidor, trafo, "LAST_GASP", ts + 30_000),
                lectura("", otro, "NORMAL", ts)
            };
            int aceptadas = m.ingesta().recibirLote("prueba", lote);

            // 3) el lote ya esta procesado cuando recibirLote retorna (ingesta sincrona)
            assertEquals(2, aceptadas);
            assertEquals(2, m.repositorio.lecturasGuardadas());
            assertEquals(1, m.repositorio.eventosGuardados());
            assertEquals(EstadoOperativo.SinServicio, m.repositorio.estadosGuardados().get(trafo).estado);
            assertEquals(3, m.servidor.ingesta().lecturasRecibidas());
            assertEquals(2, m.servidor.ingesta().lecturasAceptadas());
            assertEquals(1, m.servidor.ingesta().lecturasRechazadas());

            // 4) el observador recibio el callback con el transformador en SinServicio
            EstadoTransformador[] cambios = oyente.recibidos.poll(5, TimeUnit.SECONDS);
            assertNotNull(cambios, "el observador no recibio el callback");
            assertEquals(1, cambios.length);
            assertEquals(trafo, cambios[0].transformerId);
            assertEquals(EstadoOperativo.SinServicio, cambios[0].estado);
            assertEquals("LAST_GASP", cambios[0].ultimoEvento);

            // 5) y la consulta de estado lo refleja
            for (EstadoTransformador e : m.estadoRed().consultarEstado(cred)) {
                if (e.transformerId.equals(trafo)) {
                    assertEquals(EstadoOperativo.SinServicio, e.estado);
                }
            }
        }
    }

    @Test
    void elObservadorSoloRecibeLasZonasDeSuSesion(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String trafoAjeno = m.mapa.transformadores().get(m.mapa.transformadores().size() - 1);   // otro circuito
            String medidor = m.mapa.medidoresDe(trafoAjeno).get(0);
            Credencial cred = m.credencial("operador01");            // zona del primer circuito
            Oyente oyente = new Oyente();
            ObjectAdapter adaptadorCb = m.cliente.createObjectAdapterWithEndpoints("cb", "tcp -h 127.0.0.1");
            ObservadorEstadoPrx obs = ObservadorEstadoPrx.uncheckedCast(adaptadorCb.addWithUUID(oyente));
            adaptadorCb.activate();
            m.estadoRed().suscribir(cred, obs);

            m.ingesta().recibirLote("prueba", new Lectura[] {lectura(medidor, trafoAjeno, "LAST_GASP", 1_700_000_000_000L)});

            assertEquals(1, m.repositorio.eventosGuardados());       // se guardo...
            assertEquals(null, oyente.recibidos.poll(500, TimeUnit.MILLISECONDS));   // ...pero no es de su zona
        }
    }
}
