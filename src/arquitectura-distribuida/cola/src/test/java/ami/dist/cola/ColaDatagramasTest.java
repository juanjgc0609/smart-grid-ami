package ami.dist.cola;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.Util;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ColaDatagramasTest {
    static MensajeCola mensaje(String id,Prioridad p) {
        return new MensajeCola(p,"corrida",id,new Lectura[]{new Lectura("M","T",1,120,1,1,"NORMAL",2)},1);
    }
    private static final class Entorno implements AutoCloseable {
        final Communicator servidor=Util.initialize(),cliente=Util.initialize();
        final ColaDatagramasPrx remoto;
        final ColaDatagramasI cola;
        Entorno(int alta,int normal,int bytes) {
            cola=new ColaDatagramasI(alta,normal,bytes);
            var a=servidor.createObjectAdapterWithEndpoints("Cola","tcp -h 127.0.0.1 -p 0");
            var p=a.add(cola,Util.stringToIdentity("ColaDatagramas"));a.activate();
            remoto=ColaDatagramasPrx.uncheckedCast(cliente.stringToProxy(p.toString()));
        }
        public void close() { cliente.destroy();servidor.destroy(); }
    }
    @Test void prioridadCarrilesLlenosYContadores() throws Exception {
        try(var e=new Entorno(1,1,4096)) {
            e.remoto.encolar(mensaje("normal",Prioridad.PrioridadNormal));
            e.remoto.encolar(mensaje("alta",Prioridad.PrioridadAlta));
            assertThrows(ColaLlena.class,()->e.remoto.encolar(mensaje("otra",Prioridad.PrioridadAlta)));
            assertThrows(ColaLlena.class,()->e.remoto.encolar(mensaje("otra",Prioridad.PrioridadNormal)));
            assertEquals(2,e.remoto.profundidad());
            var lote=e.remoto.tomar(10,0);assertEquals("alta",lote[0].idMensaje);assertEquals("normal",lote[1].idMensaje);
            assertEquals(2,e.cola.tomados());assertEquals(1,e.cola.colaLlenaAlta());assertEquals(1,e.cola.colaLlenaNormal());
        }
    }
    @Test void respuestaSeCortaPorBytesYSiguienteTomarConservaResto() throws Exception {
        var m=mensaje("a",Prioridad.PrioridadNormal);
        int presupuesto=(int)(128+ColaDatagramasI.bytes(m)*2-1);
        try(var e=new Entorno(2,3,Math.max(512,presupuesto))) {
            // Las cadenas se alargan para que dos mensajes superen el presupuesto minimo de 512.
            m.lecturas[0].meterId="M".repeat(100);
            e.remoto.encolar(m);e.remoto.encolar(m);
            assertEquals(1,e.remoto.tomar(10,0).length);assertEquals(1,e.remoto.profundidad());
            assertEquals(1,e.remoto.tomar(10,0).length);
        }
    }
    @Test void mensajeInvalidoSeRechazaSinEncolar() {
        var cola=new ColaDatagramasI(1,1,4096);
        assertThrows(ColaLlena.class,()->cola.encolar(new MensajeCola(Prioridad.PrioridadAlta,"c","",null,1),null));
        assertThrows(ColaLlena.class,()->cola.encolar(null,null));
        assertEquals(0,cola.profundidad(null));
    }
    @Test void vacioEsperaYRetornaSinDormirEnLaPrueba() {
        try(var e=new Entorno(1,1,4096)) {
            long inicio=System.nanoTime();assertEquals(0,e.remoto.tomar(1,60).length);
            assertTrue(System.nanoTime()-inicio>=java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(50));
            assertEquals(0,e.remoto.tomar(0,1000).length);
        }
    }
}
