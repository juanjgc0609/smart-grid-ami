package ami.dist.estado;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.estado.*;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.Util;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

@Timeout(20)
class EstadoRedTest {
    static EstadoTransformador estado(String id,String zona,long ts) { return new EstadoTransformador(id,"C",zona,EstadoOperativo.Critico,"TAMPER_ALARM",ts,1); }
    static Communicator nuevo() {
        var d=new InitializationData();d.properties=Util.createProperties();d.properties.setProperty("Ice.ThreadPool.Server.Size","4");return Util.initialize(d);
    }
    static final class Entorno implements AutoCloseable {
        final Communicator servidor=nuevo(),cliente=nuevo();
        final EntregadorEnPool pool=new EntregadorEnPool(2,200);
        final TableroEstado tablero=new TableroEstado(pool);
        final ServicioEstadoRedPrx estado;
        final PublicadorEstadoPrx publicador;
        final com.zeroc.Ice.ObjectAdapter callbacks;
        Entorno() {
            tablero.inicializar(new EstadoTransformador[]{estado("T1","Z1",0),estado("T2","Z2",0)});
            var a=servidor.createObjectAdapterWithEndpoints("Estado","tcp -h 127.0.0.1 -p 0");
            var e=a.add(new ServicioEstadoRedI(tablero),Util.stringToIdentity("ServicioEstadoRed"));
            var p=a.add(new PublicadorEstadoI(tablero),Util.stringToIdentity("PublicadorEstado"));a.activate();
            estado=ServicioEstadoRedPrx.uncheckedCast(cliente.stringToProxy(e.toString()));
            publicador=PublicadorEstadoPrx.uncheckedCast(cliente.stringToProxy(p.toString()));
            callbacks=cliente.createObjectAdapterWithEndpoints("Callbacks","tcp -h 127.0.0.1 -p 0");callbacks.activate();
        }
        ObservadorEstadoPrx observador(String id,ObservadorEstado servant) { return ObservadorEstadoPrx.uncheckedCast(callbacks.add(servant,Util.stringToIdentity(id))); }
        public void close() { pool.cerrar();cliente.destroy();servidor.destroy(); }
    }
    @Test void zonasFiltranFotoYCallback() throws Exception {
        try(var e=new Entorno()) {
            var avisos=new LinkedBlockingQueue<EstadoTransformador[]>();
            var obs=e.observador("uno",(c,a)->avisos.add(c));
            assertEquals(1,e.estado.suscribir(new Credencial("",new String[]{"Z1"}),obs).length);
            e.publicador.publicarCambios(new EstadoTransformador[]{estado("T1","Z1",2),estado("T2","Z2",2)});
            var recibidos=avisos.poll(2,TimeUnit.SECONDS);assertNotNull(recibidos);assertEquals(1,recibidos.length);assertEquals("T1",recibidos[0].transformerId);
            e.estado.cancelar(obs);assertEquals(0,e.tablero.cantidadObservadores());
        }
    }
    @Test void lentoNoRetrasaOtroHiloYEsRetiradoTrasTimeout() throws Exception {
        var liberar=new CountDownLatch(1);var entro=new CountDownLatch(1);var rapido=new CountDownLatch(1);
        try(var e=new Entorno()) {
            try {
                var lento=e.observador("lento",(c,a)-> { entro.countDown();try { liberar.await(5,TimeUnit.SECONDS); } catch(InterruptedException ex) { Thread.currentThread().interrupt(); } });
                var bueno=e.observador("rapido",(c,a)->rapido.countDown());
                var cred=new Credencial("",new String[]{"Z1"});e.estado.suscribir(cred,lento);e.estado.suscribir(cred,bueno);
                e.publicador.publicarCambios(new EstadoTransformador[]{estado("T1","Z1",3)});
                assertTrue(entro.await(2,TimeUnit.SECONDS));assertTrue(rapido.await(2,TimeUnit.SECONDS));
                long fin=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while(e.tablero.cantidadObservadores()!=1 && System.nanoTime()<fin) Thread.yield();
                assertEquals(1,e.tablero.cantidadObservadores());assertEquals(1,e.pool.observadoresRetirados());
            } finally { liberar.countDown(); }
        }
    }
    @Test void fotoConcurrenteNoPierdePublicacion() throws Exception {
        try(var e=new Entorno()) {
            var avisos=new LinkedBlockingQueue<EstadoTransformador[]>();var obs=e.observador("foto",(c,a)->avisos.add(c));
            var inicio=new CyclicBarrier(2);var hilos=Executors.newFixedThreadPool(2);
            try {
                var foto=hilos.submit(()->{inicio.await();return e.estado.suscribir(new Credencial("",new String[]{"Z1"}),obs);});
                var envio=hilos.submit(()->{inicio.await();e.publicador.publicarCambios(new EstadoTransformador[]{estado("T1","Z1",10)});return 0;});
                var inicial=foto.get(3,TimeUnit.SECONDS);envio.get(3,TimeUnit.SECONDS);
                if(inicial[0].tsMedicion<10) { var cambio=avisos.poll(2,TimeUnit.SECONDS);assertNotNull(cambio);assertEquals(10,cambio[0].tsMedicion); }
                assertEquals(10,e.estado.consultarEstado(new Credencial("",new String[]{"Z1"}))[0].tsMedicion);
            } finally { hilos.shutdownNow(); }
        }
    }
}
