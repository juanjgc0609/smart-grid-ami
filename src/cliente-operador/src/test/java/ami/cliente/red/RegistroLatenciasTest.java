package ami.cliente.red;

import static org.junit.jupiter.api.Assertions.assertEquals;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import ami.cliente.falso.ServidorFalso;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RegistroLatenciasTest {

    private static EstadoTransformador cambio(String id, long tsEmision) {
        return ServidorFalso.estado(id, "MT-01", "Zona A", EstadoOperativo.Critico, "TAMPER", 1000, tsEmision);
    }

    @Test
    void laLatenciaEsRecibidoMenosEmision() {
        RegistroLatencias r = new RegistroLatencias(10);
        r.registrar("operador01", cambio("T-1", 1000), 1030);
        List<RegistroLatencias.Medida> m = r.copia();
        assertEquals(1, m.size());
        assertEquals(30, m.get(0).latenciaMs());
        assertEquals("operador01", m.get(0).operador());
        assertEquals("Zona A", m.get(0).zona());
        assertEquals("Critico", m.get(0).estado());
    }

    @Test
    void conElTopeDescartaYLoCuenta() {
        RegistroLatencias r = new RegistroLatencias(2);
        for (int i = 0; i < 5; i++) {
            r.registrar("o", cambio("T-1", 100), 110);
        }
        assertEquals(2, r.cantidad());
        assertEquals(3, r.descartadas());
    }

    @Test
    void laCopiaNoCambiaSiSeSigueRegistrando() {
        RegistroLatencias r = new RegistroLatencias(10);
        r.registrar("o", cambio("T-1", 100), 110);
        List<RegistroLatencias.Medida> copia = r.copia();
        r.registrar("o", cambio("T-2", 100), 120);
        assertEquals(1, copia.size());
        assertEquals(2, r.cantidad());
    }

    @Test
    void percentilPorRangoMasCercano() {
        List<Long> v = new ArrayList<>();
        for (long i = 1; i <= 100; i++) {
            v.add(i);
        }
        assertEquals(50, RegistroLatencias.percentil(v, 50));
        assertEquals(95, RegistroLatencias.percentil(v, 95));
        assertEquals(99, RegistroLatencias.percentil(v, 99));
        assertEquals(100, RegistroLatencias.percentil(v, 100));
        assertEquals(1, RegistroLatencias.percentil(v, 0));
        assertEquals(0, RegistroLatencias.percentil(new ArrayList<>(), 95));
        assertEquals(7, RegistroLatencias.percentil(List.of(7L), 99));
    }

    @Test
    void variosHilosRegistranSinPerderMedidas() throws Exception {
        RegistroLatencias r = new RegistroLatencias(100_000);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (int h = 0; h < 4; h++) {
            pool.submit(() -> {
                for (int i = 0; i < 1000; i++) {
                    r.registrar("o", cambio("T-1", 1), 2);
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        assertEquals(4000, r.cantidad());
    }
}
