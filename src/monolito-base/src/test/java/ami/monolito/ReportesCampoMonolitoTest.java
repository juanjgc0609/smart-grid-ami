package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.GestorReportesCampoPrx;
import SmartGrid.ObservadorEstado;
import SmartGrid.ObservadorEstadoPrx;
import SmartGrid.ReporteCampo;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R1.3 -> R4.2 en el monolito: el reporte de la cuadrilla se guarda y le llega al operador como alarma. */
class ReportesCampoMonolitoTest {

    private static final class Oyente implements ObservadorEstado {
        final BlockingQueue<EstadoTransformador[]> recibidos = new LinkedBlockingQueue<>();

        @Override
        public void estadoCambiado(EstadoTransformador[] cambios, Current current) {
            recibidos.add(cambios);
        }
    }

    @Test
    void reporteSeGuardaYNotificaAlOperador(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            String trafo = m.mapa.transformadores().get(0);
            Oyente oyente = new Oyente();
            ObjectAdapter adaptadorCb = m.cliente.createObjectAdapterWithEndpoints("cb", "tcp -h 127.0.0.1");
            ObservadorEstadoPrx obs = ObservadorEstadoPrx.uncheckedCast(adaptadorCb.addWithUUID(oyente));
            adaptadorCb.activate();
            m.estadoRed().suscribir(m.credencial("operador01"), obs);

            GestorReportesCampoPrx gestor = GestorReportesCampoPrx.uncheckedCast(
                    m.cliente.stringToProxy(m.servidor.proxy("GestorReportesCampo").toString()));
            ReporteCampo r = new ReporteCampo("REP-prueba-1", 1_700_000_000_000L, "CUAD-03", trafo, "MACRO-" + trafo,
                    "fusible primario fundido", "Alta", "REGISTRADO", System.currentTimeMillis());
            gestor.registrarReporte(r);

            assertEquals(1, m.repositorio.reportesGuardados());
            EstadoTransformador[] cambios = oyente.recibidos.poll(5, TimeUnit.SECONDS);   // entrega sincrona
            assertNotNull(cambios);
            assertEquals(1, cambios.length);
            assertEquals(trafo, cambios[0].transformerId);
            assertEquals(EstadoOperativo.SinServicio, cambios[0].estado);
            assertEquals("CAMPO:fusible primario fundido", cambios[0].ultimoEvento);
            assertEquals(EstadoOperativo.SinServicio, m.repositorio.estadosGuardados().get(trafo).estado);

            gestor.registrarReporte(r);                       // reenvio idempotente: no duplica ni vuelve a notificar
            assertEquals(1, m.repositorio.reportesGuardados());
            assertNull(oyente.recibidos.poll(300, TimeUnit.MILLISECONDS));
        }
    }
}
