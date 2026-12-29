package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.Lectura;
import SmartGrid.ObservadorEstado;
import SmartGrid.ObservadorEstadoPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Fallos de la linea base: observador lento, base que falla en guardarEstados y reenvio de un lote. */
class IngestaFallosTest {

    /** Observador que se queda esperando (hasta que la prueba lo libere) y cuenta cuantas veces lo llamaron. */
    private static final class OyenteLento implements ObservadorEstado {
        final AtomicInteger llamadas = new AtomicInteger();
        final CountDownLatch liberar = new CountDownLatch(1);
        final CountDownLatch llego = new CountDownLatch(1);   // se libera cuando la primera llamada ya entro al observador

        @Override
        public void estadoCambiado(EstadoTransformador[] cambios, Current current) {
            llamadas.incrementAndGet();
            llego.countDown();
            try {
                liberar.await(10, TimeUnit.SECONDS);          // mas que el timeout del monolito, sin dormir a ciegas
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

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

    private static ObservadorEstadoPrx publicar(MonolitoDePrueba m, ObservadorEstado oyente, String adaptador)
            throws Exception {
        ObjectAdapter a = m.cliente.createObjectAdapterWithEndpoints(adaptador, "tcp -h 127.0.0.1");
        ObservadorEstadoPrx prx = ObservadorEstadoPrx.uncheckedCast(a.addWithUUID(oyente));
        a.activate();
        return prx;
    }

    @Test
    void observadorMasLentoQueElTimeoutNoBloqueaElLoteYQuedaRetirado(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp, 200, false)) {
            String trafo1 = m.mapa.transformadores().get(0);
            String trafo2 = m.mapa.transformadores().get(1);          // mismo circuito: lo ve operador01
            Credencial cred = m.credencial("operador01");
            OyenteLento lento = new OyenteLento();
            try {
                m.estadoRed().suscribir(cred, publicar(m, lento, "cbLento"));
                assertEquals(1, m.servidor.cantidadObservadores());

                long ts = 1_700_000_000_000L;
                long inicio = System.nanoTime();
                m.ingesta().recibirLote("prueba", new Lectura[] {
                    lectura(m.mapa.medidoresDe(trafo1).get(0), trafo1, "LAST_GASP", ts)});
                long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicio);

                // el observador espera 10 s, pero el monolito solo espera 200 ms: el lote retorna en tiempo acotado
                assertTrue(ms < 3000, "recibirLote tardo " + ms + " ms con timeout de 200 ms");
                assertTrue(lento.llego.await(5, TimeUnit.SECONDS), "el observador nunca recibio la llamada");
                assertEquals(1, lento.llamadas.get());
                assertEquals(0, m.servidor.cantidadObservadores(), "el observador lento debe quedar retirado");

                // un segundo cambio de estado ya no lo llama
                m.ingesta().recibirLote("prueba", new Lectura[] {
                    lectura(m.mapa.medidoresDe(trafo2).get(0), trafo2, "LAST_GASP", ts)});
                assertEquals(1, lento.llamadas.get());
            } finally {
                lento.liberar.countDown();                             // libera el hilo del cliente antes de cerrar
            }
        }
    }

    @Test
    void siFallaGuardarEstadosElObservadorRecibeElCambioYElLoteSeRelanzaComoFallido(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp, 2000, true)) {
            String trafo = m.mapa.transformadores().get(0);
            String medidor = m.mapa.medidoresDe(trafo).get(0);
            Credencial cred = m.credencial("operador01");
            Oyente oyente = new Oyente();
            m.estadoRed().suscribir(cred, publicar(m, oyente, "cb"));

            long ts = 1_700_000_000_000L;
            Lectura[] lote = {lectura(medidor, trafo, "NORMAL", ts), lectura(medidor, trafo, "LAST_GASP", ts + 30_000)};
            assertThrows(ErrorAmi.class, () -> m.ingesta().recibirLote("prueba", lote));

            // memoria, tablero y observador coherentes: el cambio se publico aunque la base no lo guardo
            EstadoTransformador[] cambios = oyente.recibidos.poll(5, TimeUnit.SECONDS);
            assertNotNull(cambios, "el observador debio recibir el cambio igualmente");
            assertEquals(EstadoOperativo.SinServicio, cambios[0].estado);
            for (EstadoTransformador e : m.estadoRed().consultarEstado(cred)) {
                if (e.transformerId.equals(trafo)) {
                    assertEquals(EstadoOperativo.SinServicio, e.estado);
                }
            }
            assertTrue(m.repositorio.estadosGuardados().isEmpty(), "guardarEstados fallo: nada se guardo");

            // contadores: el lote entero cuenta como fallido (no como aceptado), aunque lecturas y evento ya
            // estaban confirmados en la base
            IngestaMonolito ing = m.servidor.ingesta();
            assertEquals(1, ing.lotes());
            assertEquals(1, ing.lotesFallidos());
            assertEquals(2, ing.lecturasEnLotesFallidos());
            assertEquals(0, ing.lecturasAceptadas());
            assertEquals(1, ing.eventosDetectados());
            assertEquals(1, ing.cambiosDeEstadoNotificados());
            assertInvarianteEnReposo(ing);
        }
    }

    /** recibidas = aceptadas + rechazadas + lecturasEnLotesFallidos (solo vale en reposo). */
    private static void assertInvarianteEnReposo(IngestaMonolito ing) {
        assertEquals(ing.lecturasRecibidas(),
                ing.lecturasAceptadas() + ing.lecturasRechazadas() + ing.lecturasEnLotesFallidos());
    }

    @Test
    void siFallaLaSegundaEscrituraGuardarEventosElInvarianteDeContadoresSeCumple(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp, 2000, "guardarEventos")) {
            String trafo = m.mapa.transformadores().get(0);
            String medidor = m.mapa.medidoresDe(trafo).get(0);
            long ts = 1_700_000_000_000L;
            Lectura[] malo = {lectura(medidor, trafo, "LAST_GASP", ts), lectura(medidor, trafo, "NORMAL", ts + 30_000)};
            assertThrows(ErrorAmi.class, () -> m.ingesta().recibirLote("prueba", malo));
            Lectura[] bueno = {lectura(medidor, trafo, "NORMAL", ts + 60_000)};   // sin evento: no llama guardarEventos
            m.ingesta().recibirLote("prueba", bueno);

            IngestaMonolito ing = m.servidor.ingesta();
            assertEquals(3, ing.lecturasRecibidas());
            assertEquals(1, ing.lecturasAceptadas());
            assertEquals(2, ing.lecturasEnLotesFallidos());
            assertEquals(1, ing.lotesFallidos());
            assertInvarianteEnReposo(ing);
        }
    }

    @Test
    void siFallaLaPrimeraEscrituraGuardarLecturasElInvarianteDeContadoresSeCumple(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp, 2000, "guardarLecturas")) {
            String trafo = m.mapa.transformadores().get(0);
            String medidor = m.mapa.medidoresDe(trafo).get(0);
            long ts = 1_700_000_000_000L;
            Lectura[] malo = {lectura(medidor, trafo, "NORMAL", ts), lectura(medidor, trafo, "NORMAL", ts + 30_000)};
            assertThrows(ErrorAmi.class, () -> m.ingesta().recibirLote("prueba", malo));

            IngestaMonolito ing = m.servidor.ingesta();
            assertEquals(1, ing.lotes());
            assertEquals(2, ing.lecturasRecibidas());
            assertEquals(0, ing.lecturasAceptadas());
            assertEquals(2, ing.lecturasEnLotesFallidos());
            assertEquals(1, ing.lotesFallidos());
            assertInvarianteEnReposo(ing);
        }
    }

    @Test
    void loteVacioCuentaComoLoteSinLecturasYElInvarianteSeCumple(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            assertEquals(0, m.ingesta().recibirLote("prueba", new Lectura[0]));
            IngestaMonolito ing = m.servidor.ingesta();
            assertEquals(1, ing.lotes());
            assertEquals(0, ing.lecturasRecibidas());
            assertEquals(0, ing.lecturasAceptadas());
            assertEquals(0, ing.lecturasRechazadas());
            assertEquals(0, ing.lotesFallidos());
            assertInvarianteEnReposo(ing);
        }
    }

    @Test
    void dosHilosCierranElServidorALaVezYAmbosRetornanConElServidorCerrado(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            CountDownLatch salida = new CountDownLatch(1);
            AtomicInteger retornaron = new AtomicInteger();
            Thread[] hilos = new Thread[2];
            for (int i = 0; i < 2; i++) {
                hilos[i] = new Thread(() -> {
                    try {
                        salida.await();
                        m.servidor.close();
                        retornaron.incrementAndGet();
                    } catch (Exception e) {
                        // no suma: la prueba falla en la asercion de abajo
                    }
                });
                hilos[i].start();
            }
            salida.countDown();
            for (Thread h : hilos) {
                h.join(10_000);
                assertFalse(h.isAlive(), "close() no retorno");
            }
            assertEquals(2, retornaron.get(), "ambos close() debian retornar sin excepcion");
            // servidor cerrado: una llamada nueva ya no llega (el proxy sale de un communicator cliente aparte)
            assertThrows(com.zeroc.Ice.LocalException.class,
                    () -> m.ingesta().recibirLote("prueba", new Lectura[0]));
        }
    }

    @Test
    void reenviarUnLoteDuplicaLasLecturas(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String trafo = m.mapa.transformadores().get(0);
            String medidor = m.mapa.medidoresDe(trafo).get(0);
            long ts = 1_700_000_000_000L;
            Lectura[] lote = {lectura(medidor, trafo, "NORMAL", ts), lectura(medidor, trafo, "NORMAL", ts + 30_000)};

            m.ingesta().recibirLote("prueba", lote);
            m.ingesta().recibirLote("prueba", lote);              // mismo lote otra vez (p. ej. un reenvio)

            // comportamiento documentado: no hay deduplicacion, las lecturas quedan dos veces
            assertEquals(4, m.repositorio.lecturasGuardadas());
            assertEquals(4, m.servidor.ingesta().lecturasAceptadas());
            assertEquals(0, m.servidor.ingesta().lotesFallidos());
            assertInvarianteEnReposo(m.servidor.ingesta());
        }
    }
}
