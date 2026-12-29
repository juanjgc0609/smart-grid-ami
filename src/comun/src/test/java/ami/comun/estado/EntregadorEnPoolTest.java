package ami.comun.estado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstado;
import SmartGrid.ObservadorEstadoPrx;
import ami.comun.ice.IceDePrueba;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class EntregadorEnPoolTest {

    /** Observador de prueba: anota lo que recibe y, si se le pide, se queda esperando antes de responder. */
    private static final class Observador implements ObservadorEstado {
        final List<Long> recibidos = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch llegaron;
        final CountDownLatch bloqueo;                // null = responde enseguida

        Observador(int esperados, CountDownLatch bloqueo) {
            this.llegaron = new CountDownLatch(esperados);
            this.bloqueo = bloqueo;
        }

        @Override
        public void estadoCambiado(EstadoTransformador[] cambios, Current current) {
            if (bloqueo != null) {
                try {
                    bloqueo.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            recibidos.add(cambios[0].tsMedicion);
            llegaron.countDown();
        }
    }

    private Communicator com;
    private ObjectAdapter adaptador;
    private EntregadorEnPool entregador;

    @BeforeEach
    void preparar() {
        com = IceDePrueba.nuevo();
        adaptador = IceDePrueba.adaptador(com, "Obs");
    }

    @AfterEach
    void limpiar() {
        if (entregador != null) {
            entregador.cerrar();
        }
        com.destroy();
    }

    private ObservadorEstadoPrx publicar(Observador o) {
        return ObservadorEstadoPrx.uncheckedCast(adaptador.addWithUUID(o));
    }

    private static EstadoTransformador[] cambio(long ts) {
        return new EstadoTransformador[] {
            new EstadoTransformador("T-1", "C-1", "Z-1", EstadoOperativo.Alerta, "X", ts, 0L)};
    }

    @Test
    void conservaElOrdenDeLasEntregasAUnMismoObservadorConVariosHilos() throws Exception {
        entregador = new EntregadorEnPool(4, 5000);
        Observador a = new Observador(200, null);
        Observador b = new Observador(200, null);
        ObservadorEstadoPrx pa = publicar(a);
        ObservadorEstadoPrx pb = publicar(b);
        for (long i = 0; i < 200; i++) {                       // entregas intercaladas a dos observadores
            entregador.entregar(pa, cambio(i), () -> { });
            entregador.entregar(pb, cambio(i), () -> { });
        }
        assertTrue(a.llegaron.await(20, TimeUnit.SECONDS));
        assertTrue(b.llegaron.await(20, TimeUnit.SECONDS));
        for (long i = 0; i < 200; i++) {
            assertEquals(i, a.recibidos.get((int) i), "A recibio fuera de orden");
            assertEquals(i, b.recibidos.get((int) i), "B recibio fuera de orden");
        }
        assertEquals(400, entregador.notificacionesEnviadas());
    }

    @Test
    void unObservadorColgadoNoRetrasaALosDeOtroHilo() throws Exception {
        entregador = new EntregadorEnPool(2, 15000);
        CountDownLatch liberar = new CountDownLatch(1);
        Observador lento = new Observador(1, liberar);
        Observador rapido = new Observador(1, null);
        entregador.entregar(publicar(lento), cambio(1), () -> { });      // primer observador: hilo 0
        entregador.entregar(publicar(rapido), cambio(2), () -> { });     // segundo observador: hilo 1
        try {
            assertTrue(rapido.llegaron.await(10, TimeUnit.SECONDS), "el rapido quedo esperando al lento");
            assertEquals(1, lento.llegaron.getCount());                  // el lento sigue bloqueado
        } finally {
            liberar.countDown();
        }
        assertTrue(lento.llegaron.await(10, TimeUnit.SECONDS));
    }

    @Test
    void elObservadorQueFallaSeRetiraYSusEntregasEnColaSeSaltan() throws Exception {
        entregador = new EntregadorEnPool(1, 15000);              // un solo hilo: el orden de la cola es total
        CountDownLatch liberar = new CountDownLatch(1);
        Observador bloqueador = new Observador(1, liberar);
        ObservadorEstadoPrx vivo = publicar(bloqueador);
        // observador muerto: su communicator se destruye, nadie escucha ya en ese puerto
        Communicator comMuerto = IceDePrueba.nuevo();
        ObservadorEstadoPrx muerto = ObservadorEstadoPrx.uncheckedCast(
                IceDePrueba.adaptador(comMuerto, "Muerto").addWithUUID(new Observador(1, null)));
        ObjectPrx visto = com.stringToProxy(comMuerto.proxyToString(muerto));
        ObservadorEstadoPrx muertoDesdeAqui = ObservadorEstadoPrx.uncheckedCast(visto);
        comMuerto.destroy();

        AtomicInteger retiros = new AtomicInteger();
        entregador.entregar(vivo, cambio(0), () -> { });          // ocupa el unico hilo hasta que se libere
        for (int i = 0; i < 3; i++) {                              // tres entregas al muerto, todas en cola
            entregador.entregar(muertoDesdeAqui, cambio(i), retiros::incrementAndGet);
        }
        liberar.countDown();
        assertTrue(IceDePrueba.esperar(() -> entregador.entregasSaltadas() == 2, 20_000),
                "faltaron entregas saltadas: " + entregador.entregasSaltadas());
        assertEquals(1, retiros.get(), "alFallar debe ejecutarse una sola vez");
        assertEquals(1, entregador.notificacionesFallidas());
        assertEquals(1, entregador.observadoresRetirados());
        assertEquals(1, entregador.notificacionesEnviadas());      // solo la del bloqueador
    }

    @Test
    void desdePropiedadesLeeHilosYTimeout() {
        Properties p = Util.createProperties();
        p.setProperty("Ami.HilosNotificador", "3");
        entregador = EntregadorEnPool.desde(p);                    // no debe fallar; 2000 ms por defecto
        assertEquals(0, entregador.notificacionesEnviadas());
    }
}
