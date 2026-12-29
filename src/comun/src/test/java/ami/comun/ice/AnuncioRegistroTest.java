package ami.comun.ice;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.RegistroServiciosPrx;
import com.zeroc.Ice.Util;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class AnuncioRegistroTest {
    @Test void iniciarDosVecesYTrasRetirarEsSeguro() throws Exception {
        try (var servidor=IceDePrueba.nuevo();var cliente=IceDePrueba.nuevo()) {
            var registrado=new CountDownLatch(1);
            var retirado=new CountDownLatch(1);
            var registro=new RegistroFalso() {
                @Override public void registrar(String t,String id,com.zeroc.Ice.ObjectPrx p,com.zeroc.Ice.Current c) {
                    super.registrar(t,id,p,c); registrado.countDown();
                }
                @Override public void retirar(String t,String id,com.zeroc.Ice.Current c) {
                    super.retirar(t,id,c); retirado.countDown();
                }
            };
            var prx=IceDePrueba.adaptador(servidor,"Reg").add(registro,Util.stringToIdentity("Registro"));
            var remoto=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(prx.toString()));
            var anuncio=new AnuncioRegistro(remoto,"instancia",3600,1000);
            try {
                anuncio.agregar("tipo",prx); anuncio.iniciar(); anuncio.iniciar();
                assertTrue(registrado.await(2,TimeUnit.SECONDS));
            } finally { anuncio.retirar(); }
            anuncio.retirar(); anuncio.iniciar();
            assertTrue(retirado.await(2,TimeUnit.SECONDS));
            assertEquals(1,registro.registros.get());
            assertEquals(1,registro.retirados.size());
            assertNull(registro.registrado("tipo"));
        }
    }

    @Test void retirarNoEsperaElSiguienteLatido() throws Exception {
        try (var servidor=IceDePrueba.nuevo();var cliente=IceDePrueba.nuevo()) {
            var registrado=new CountDownLatch(1);
            var registro=new RegistroFalso() {
                @Override public void registrar(String t,String id,com.zeroc.Ice.ObjectPrx p,com.zeroc.Ice.Current c) {
                    super.registrar(t,id,p,c); registrado.countDown();
                }
            };
            var prx=IceDePrueba.adaptador(servidor,"Reg").add(registro,Util.stringToIdentity("Registro"));
            var remoto=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(prx.toString()));
            var anuncio=new AnuncioRegistro(remoto,"instancia",1,1000);
            anuncio.agregar("tipo",prx); anuncio.iniciar();
            assertTrue(registrado.await(2,TimeUnit.SECONDS));
            Thread.sleep(100);                       // deja programado el siguiente latido
            long ini=System.nanoTime();
            anuncio.retirar();
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-ini)<1000);
        }
    }
}
