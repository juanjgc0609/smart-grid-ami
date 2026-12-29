package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import ami.simulador.canal.CanalConFallos;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.canal.ResultadoEnvio;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** (d) CanalConFallos descarta lotes o pierde la confirmacion segun su configuracion (con semilla fija). */
class CanalConFallosTest {

    /** Destino falso: cuenta los lotes que realmente le llegan. */
    private static final class Destino implements CanalEnvio {
        final AtomicInteger llamadas = new AtomicInteger();

        @Override
        public ResultadoEnvio enviar(Lectura[] lote) {
            llamadas.incrementAndGet();
            return ResultadoEnvio.exito(lote.length, lote.length, 1_000L);
        }

        @Override
        public void cerrar() { }
    }

    private static final Lectura[] LOTE = new Lectura[3];

    @Test
    void perdidaDeterministaPorIdentidadDelLote() {
        Destino destino = new Destino();
        CanalConFallos canal = new CanalConFallos(destino, 0, 0, 0.5, 0, 7L);
        CanalConFallos referencia = new CanalConFallos(new Destino(), 0, 0, 0.5, 0, 7L);
        int descartados = 0;
        for (int i = 0; i < 200; i++) {
            Lectura[] lote = {new Lectura("SM-" + i, "T-1", i * 30000L, 120, 1, 1, "NORMAL", 0)};
            ResultadoEnvio r = canal.enviar(lote);
            assertEquals(referencia.enviar(lote).fallido, r.fallido, "lote " + i);
            if (r.fallido) {
                descartados++;
                assertEquals(-1, r.latenciaNs);
                assertTrue(r.perdidoSeguro);
            }
        }
        assertTrue(descartados > 50 && descartados < 150);
        assertEquals(200 - descartados, destino.llamadas.get(), "al destino solo llegan los no descartados");
    }

    @Test
    void perderAckEntregaPeroAvisaFallo() {
        Destino destino = new Destino();
        CanalConFallos canal = new CanalConFallos(destino, 0, 0, 0, 1.0, 7L);
        ResultadoEnvio r = canal.enviar(LOTE);
        assertTrue(r.fallido, "el emisor no se entera de la entrega");
        assertEquals(1, destino.llamadas.get(), "pero el lote SI llego (si el emisor reintenta habra duplicado)");
    }

    @Test
    void corteDescartaTodoSoloDentroDeLaVentana() {
        Destino destino = new Destino();
        double[] reloj = {0};
        CanalConFallos canal = new CanalConFallos(destino, 10, 5, 0, 0, 1L, () -> reloj[0]);
        reloj[0] = 9.9;
        assertFalse(canal.enviar(LOTE).fallido);
        reloj[0] = 10;
        assertTrue(canal.enviar(LOTE).fallido);
        reloj[0] = 14.9;
        assertTrue(canal.enviarCriticos(LOTE).fallido);
        reloj[0] = 15;
        assertFalse(canal.enviar(LOTE).fallido);
        assertEquals(2, destino.llamadas.get());
    }

    @Test
    void sinFallosNoCambiaNada() {
        Destino destino = new Destino();
        CanalConFallos canal = new CanalConFallos(destino, 0, 0, 0, 0, 1L);
        for (int i = 0; i < 20; i++) {
            assertFalse(canal.enviar(LOTE).fallido);
        }
        assertEquals(20, destino.llamadas.get());
    }
    @Test
    void ordenDeHilosNoCambiaDecisionYReintentoCruzaEnlace() {
        var destino = new Destino();
        var a = new CanalConFallos(destino,0,0,0.5,0,42);
        var b = new CanalConFallos(new Destino(),0,0,0.5,0,42);
        boolean[] decisiones = new boolean[100];
        boolean cambiaIntento = false;
        for(int i=0;i<100;i++) {
            Lectura[] lote={new Lectura("SM-"+i,"T-1",30000L*i,120,1,1,"NORMAL",0)};
            decisiones[i]=a.enviar(lote).fallido;
            cambiaIntento |= decisiones[i] != a.enviar(lote,2).fallido;
        }
        for(int i=99;i>=0;i--) {
            Lectura[] lote={new Lectura("SM-"+i,"T-1",30000L*i,120,1,1,"NORMAL",999)};
            assertEquals(decisiones[i],b.enviarCriticos(lote).fallido);
        }
        assertTrue(cambiaIntento);
        assertTrue(destino.llamadas.get()>0 && destino.llamadas.get()<200);
    }
}
