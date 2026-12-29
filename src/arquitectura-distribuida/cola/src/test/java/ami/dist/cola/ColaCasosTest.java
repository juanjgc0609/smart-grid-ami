package ami.dist.cola;

import static org.junit.jupiter.api.Assertions.*;
import static ami.dist.cola.ColaDatagramasTest.mensaje;
import SmartGrid.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

@Timeout(10)
class ColaCasosTest {

    // Los mensajes de prioridad alta salen antes que los normales y, dentro de cada carril,
    // en orden de llegada: las senales criticas no esperan detras del trafico normal.
    @Test
    void fifoDentroDeCadaCarrilYAltaAntesDeNormal() throws Exception {
        var cola = new ColaDatagramasI(3, 3, 4096);
        cola.encolar(mensaje("n1", Prioridad.PrioridadNormal), null);
        cola.encolar(mensaje("a1", Prioridad.PrioridadAlta), null);
        cola.encolar(mensaje("n2", Prioridad.PrioridadNormal), null);
        cola.encolar(mensaje("a2", Prioridad.PrioridadAlta), null);

        var tomados = cola.tomar(4, 0, null);

        var ids = java.util.Arrays.stream(tomados).map(m -> m.idMensaje).toArray(String[]::new);
        assertArrayEquals(new String[]{"a1", "a2", "n1", "n2"}, ids);
    }

    // Con la cola llena, encolar lanza ColaLlena (contrapresion hacia el productor) y,
    // al liberar espacio, se puede reintentar: la cola no crece sin limite ni pierde el control.
    @Test
    void contrapresionPermiteReintentarAlLiberarCapacidad() throws Exception {
        var cola = new ColaDatagramasI(1, 1, 4096);
        var mensaje = mensaje("n", Prioridad.PrioridadNormal);
        cola.encolar(mensaje, null);

        assertThrows(ColaLlena.class, () -> cola.encolar(mensaje, null));
        assertEquals(1, cola.encoladosNormal());
        assertEquals(1, cola.tomar(1, 0, null).length);

        cola.encolar(mensaje, null);

        assertEquals(2, cola.encoladosNormal());
        assertEquals(1, cola.profundidadMax());
    }

    // Un consumidor que espera en una cola vacia se despierta cuando el productor encola,
    // y recibe los 20 mensajes en el mismo orden: es el patron productor-consumidor sin perdidas.
    @Test
    void productorDespiertaConsumidorYConservaOrden() throws Exception {
        final int total = 20;
        var cola = new ColaDatagramasI(1, 32, 16384);
        var consumidorListo = new CountDownLatch(1);
        var hilos = Executors.newFixedThreadPool(2);
        try {
            var consumidor = hilos.submit(() -> {
                consumidorListo.countDown();
                var ids = new java.util.ArrayList<String>();
                while (ids.size() < total) {
                    var lote = cola.tomar(3, 2000, null);
                    if (lote.length == 0) {
                        throw new AssertionError("no llego el productor");
                    }
                    for (var mensaje : lote) {
                        ids.add(mensaje.idMensaje);
                    }
                }
                return ids;
            });
            var productor = hilos.submit(() -> {
                consumidorListo.await();
                for (int i = 0; i < total; i++) {
                    cola.encolar(mensaje("" + i, Prioridad.PrioridadNormal), null);
                }
                return null;
            });

            productor.get(2, TimeUnit.SECONDS);
            var ids = consumidor.get(2, TimeUnit.SECONDS);

            for (int i = 0; i < total; i++) {
                assertEquals("" + i, ids.get(i));
            }
            assertEquals(0, cola.profundidad(null));
            assertEquals(total, cola.tomados());
        } finally {
            hilos.shutdownNow();
        }
    }

    // Interrumpir un hilo que espera en tomar lo libera y devuelve un lote vacio: asi un
    // consumidor bloqueado puede terminar al apagar el servicio sin quedarse colgado.
    @Test
    void interrupcionTerminaEsperaDeConsumidorAlApagar() throws Exception {
        var cola = new ColaDatagramasI(1, 1, 4096);
        var consumidorEsperando = new CountDownLatch(1);
        var consumidorTermino = new CountDownLatch(1);
        // El resultado se guarda aqui y se afirma en el hilo de la prueba: una asercion
        // dentro de un Thread crudo no haria fallar la prueba.
        var tamanoDelLote = new AtomicInteger(-1);
        var seguiaInterrumpido = new AtomicBoolean();
        var hilo = new Thread(() -> {
            consumidorEsperando.countDown();
            tamanoDelLote.set(cola.tomar(1, 5000, null).length);
            seguiaInterrumpido.set(Thread.currentThread().isInterrupted());
            consumidorTermino.countDown();
        });
        try {
            hilo.start();
            assertTrue(consumidorEsperando.await(1, TimeUnit.SECONDS));

            hilo.interrupt();

            assertTrue(consumidorTermino.await(1, TimeUnit.SECONDS));
            assertEquals(0, tamanoDelLote.get());
            assertTrue(seguiaInterrumpido.get());
        } finally {
            hilo.interrupt();
            hilo.join(1000);
        }
    }

    // La cola no tiene acuse ni reentrega: tomar retira el mensaje definitivamente y, si el
    // consumidor falla, hay que volver a encolarlo a mano. La recuperacion confiable
    // corresponde a la bandeja y al recuperador de la ingesta, no a esta cola.
    @Test
    void tomarRetiraElMensajeYNoHayReentregaAutomatica() throws Exception {
        var cola = new ColaDatagramasI(1, 1, 4096);
        cola.encolar(mensaje("critica", Prioridad.PrioridadAlta), null);

        var retirado = cola.tomar(1, 0, null)[0];

        assertEquals(0, cola.tomar(1, 0, null).length);

        cola.encolar(retirado, null);

        assertEquals("critica", cola.tomar(1, 0, null)[0].idMensaje);
        assertEquals(2, cola.tomados());
    }
}
