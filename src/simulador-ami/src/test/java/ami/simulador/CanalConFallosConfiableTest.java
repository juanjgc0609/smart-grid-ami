package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import SmartGrid.SenalCritica;
import ami.simulador.canal.CanalConFallos;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.canal.ResultadoConfiable;
import ami.simulador.canal.ResultadoEnvio;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** CanalConFallos.entregarConfiable: los fallos se deciden por senal con semilla + idMensaje + intento. */
class CanalConFallosConfiableTest {

    /** Destino falso: anota las senales que le llegan y las confirma todas. */
    private static final class Destino implements CanalEnvio {
        final List<String> recibidas = new ArrayList<>();

        @Override public ResultadoEnvio enviar(Lectura[] lote) { throw new AssertionError("no debe usarse"); }

        @Override
        public ResultadoConfiable entregarConfiable(SenalCritica[] senales, int intento) {
            for (SenalCritica s : senales) recibidas.add(s.idMensaje);
            return ResultadoConfiable.confirmados(Arrays.stream(senales).map(s -> s.idMensaje).toArray(String[]::new));
        }

        @Override public void cerrar() { }
    }

    private static SenalCritica senal(int i) {
        Lectura l = new Lectura("SM-" + i, "T-1", 30_000L * i, 120, 1, 1, "LAST_GASP", 1);
        return new SenalCritica("c-SM-" + i + "-1", "SM-" + i, 1, l);
    }

    private static SenalCritica[] lote(int n) {
        SenalCritica[] s = new SenalCritica[n];
        for (int i = 0; i < n; i++) s[i] = senal(i);
        return s;
    }

    @Test
    void decisionDeterministaPorIdMensajeEIntento() {
        Destino d1 = new Destino(), d2 = new Destino();
        CanalConFallos a = new CanalConFallos(d1, 0, 0, 0.5, 0, 7L);
        CanalConFallos b = new CanalConFallos(d2, 0, 0, 0.5, 0, 7L);
        boolean cambiaConElIntento = false;
        for (int i = 0; i < 200; i++) {
            SenalCritica[] una = {senal(i)};
            boolean llegoA = a.entregarConfiable(una, 1).idsConfirmados.length > 0;
            boolean llegoB = b.entregarConfiable(una, 1).idsConfirmados.length > 0;
            assertEquals(llegoA, llegoB, "misma semilla, mismo id, mismo intento");
            cambiaConElIntento |= llegoA != (a.entregarConfiable(una, 2).idsConfirmados.length > 0);
        }
        assertTrue(cambiaConElIntento, "otro intento sortea de nuevo");
        assertTrue(d1.recibidas.size() > 50 && d1.recibidas.size() < 300);
    }

    @Test
    void laPerdidaSeAplicaPorSenalDentroDelLote() {
        Destino d = new Destino();
        CanalConFallos canal = new CanalConFallos(d, 0, 0, 0.5, 0, 3L);
        ResultadoConfiable r = canal.entregarConfiable(lote(100), 1);
        assertFalse(r.fallo);
        assertTrue(d.recibidas.size() > 10 && d.recibidas.size() < 90, "llega solo una parte");
        assertEquals(d.recibidas, Arrays.asList(r.idsConfirmados), "sin PerderAck se confirma lo que llego");
    }

    @Test
    void perderAckEntregaPeroNoConfirma() {
        Destino d = new Destino();
        CanalConFallos canal = new CanalConFallos(d, 0, 0, 0, 1.0, 7L);
        ResultadoConfiable r = canal.entregarConfiable(lote(5), 1);
        assertEquals(5, d.recibidas.size(), "las senales SI llegaron");
        assertEquals(0, r.idsConfirmados.length, "pero ningun acuse vuelve");
        assertFalse(r.fallo, "la llamada se completo; solo se perdieron acuses");
    }

    @Test
    void perdidaTotalNoEntregaNadaPeroNoEsFalloDelCanal() {
        Destino d = new Destino();
        ResultadoConfiable r = new CanalConFallos(d, 0, 0, 1.0, 0, 7L).entregarConfiable(lote(5), 1);
        assertFalse(r.fallo, "solo el corte de enlace es fallo");
        assertEquals(0, r.idsConfirmados.length);
        assertEquals(0, d.recibidas.size());
    }

    @Test
    void corteNoEntregaNadaSoloDentroDeLaVentana() {
        Destino d = new Destino();
        double[] reloj = {0};
        CanalConFallos canal = new CanalConFallos(d, 10, 5, 0, 0, 1L, () -> reloj[0]);
        reloj[0] = 12;
        ResultadoConfiable r = canal.entregarConfiable(lote(3), 1);
        assertTrue(r.fallo);
        assertEquals(0, r.idsConfirmados.length);
        assertEquals(0, d.recibidas.size(), "en el corte no llega nada");
        reloj[0] = 15;
        r = canal.entregarConfiable(lote(3), 1);
        assertFalse(r.fallo);
        assertEquals(3, r.idsConfirmados.length);
    }

    @Test
    void sinFallosYSinSoporteDelDestino() {
        Destino d = new Destino();
        assertEquals(4, new CanalConFallos(d, 0, 0, 0, 0, 1L).entregarConfiable(lote(4), 1).idsConfirmados.length);
        // un canal que no implementa la ruta confiable (monolito) responde "no soportado"
        CanalEnvio sinRuta = new CanalEnvio() {
            @Override public ResultadoEnvio enviar(Lectura[] lote) { return null; }
            @Override public void cerrar() { }
        };
        ResultadoConfiable r = sinRuta.entregarConfiable(lote(2), 1);
        assertTrue(r.fallo);
        assertEquals(0, r.idsConfirmados.length);
    }
}
