package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.canal.*;
import ami.simulador.fuente.FuenteDispositivo;
import ami.simulador.inyeccion.*;
import ami.simulador.metricas.RegistroEnvios;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

class EmisorTransformadorTest {
    @Test void excepcionYErrorEnTickSiempreLiberanEspera() throws Exception {
        for (boolean error : new boolean[]{false,true}) {
            var pool = Executors.newScheduledThreadPool(1);
            var r = new RegistroEnvios(); r.iniciar();
            var terminados = new CountDownLatch(1); var cerrado = new AtomicBoolean();
            FuenteDispositivo fuente = new FuenteDispositivo() {
                public String dispositivoId() { return "SM-1"; }
                public Lectura siguiente() { if(error) throw new AssertionError("prueba"); throw new IllegalStateException("prueba"); }
                public void close() { cerrado.set(true); }
            };
            CanalEnvio canal = new CanalEnvio() {
                public ResultadoEnvio enviar(Lectura[] l) { fail("No debe enviar"); return null; }
                public void cerrar() {}
            };
            try {
                var emisor = new EmisorTransformador("T-1",List.of(fuente),
                    new InyectorEventos(0,List.of("LAST_GASP"),1,List.of(),new RegistroInyecciones()),
                    canal,r,new CodigosEvento(),100,PerfilCarga.constante(1),pool,System.nanoTime(),()->false,terminados::countDown);
                emisor.arrancar();
                assertTrue(terminados.await(2,TimeUnit.SECONDS));
                assertTrue(cerrado.get()); assertEquals(1,r.emisoresDetenidosPorError());
            } finally { pool.shutdownNow(); }
        }
    }
    @Test void marcaDespuesDeLeerYProgramaPorTickAunqueElDiscoSeaLento() throws Exception {
        var pool = Executors.newScheduledThreadPool(1);
        var r = new RegistroEnvios(); r.iniciar();
        var terminados = new CountDownLatch(1);
        var marcasCorrectas = new AtomicBoolean(true);
        var codigos = new java.util.concurrent.ConcurrentHashMap<Long,String>();
        var finLectura = new AtomicLong();
        var leyendo = new CountDownLatch(1);
        var liberarLectura = new CountDownLatch(1);
        FuenteDispositivo fuente = new FuenteDispositivo() {
            int numero;
            public String dispositivoId() { return "SM-1"; }
            public Lectura siguiente() throws java.io.IOException {
                if (++numero > 5) return null;
                if (numero == 1) {
                    leyendo.countDown();
                    try { if (!liberarLectura.await(2, TimeUnit.SECONDS)) throw new java.io.IOException("No se libero lectura"); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.IOException(e); }
                }
                finLectura.set(System.currentTimeMillis());
                return new Lectura("SM-1","T-1",numero,120,1,1,"NORMAL",0);
            }
            public void close() {}
        };
        CanalEnvio canal = new CanalEnvio() {
            public ResultadoEnvio enviar(Lectura[] lote) {
                for(Lectura l:lote) {
                    if (l.tsEmision < finLectura.get()) marcasCorrectas.set(false);
                    codigos.put(l.tsMedicion,l.codigoEvento);
                }
                return ResultadoEnvio.exito(lote.length,lote.length,1);
            }
            public void cerrar() {}
        };
        try {
            var inyector = new InyectorEventos(0,List.of("LAST_GASP"),1,
                    List.of(new InyectorEventos.Programado(0.006,"SM-1","LAST_GASP")),new RegistroInyecciones());
            var emisor = new EmisorTransformador("T-1",List.of(fuente),inyector,canal,r,new CodigosEvento(),100,
                    PerfilCarga.constante(10000),pool,System.nanoTime(),()->false,terminados::countDown);
            emisor.arrancar();
            assertTrue(leyendo.await(2, TimeUnit.SECONDS));
            liberarLectura.countDown();
            assertTrue(terminados.await(3,TimeUnit.SECONDS));
            assertEquals(0,r.emisoresDetenidosPorError()); assertEquals(5,codigos.size());
            assertTrue(marcasCorrectas.get());
            assertEquals("NORMAL",codigos.get(2L)); assertEquals("LAST_GASP",codigos.get(3L));

        } finally { pool.shutdownNow(); }
    }
}
