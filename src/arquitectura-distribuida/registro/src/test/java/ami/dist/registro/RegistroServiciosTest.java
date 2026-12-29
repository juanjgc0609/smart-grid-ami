package ami.dist.registro;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import com.zeroc.Ice.Util;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RegistroServiciosTest {
    @Test void turnosRegistroIdempotenteRetiroYTipoVacioPorTcp() throws Exception {
        try(var servidor=Util.initialize();var cliente=Util.initialize()) {
            var s=new RegistroServiciosI(0,System::currentTimeMillis);
            var a=servidor.createObjectAdapterWithEndpoints("Registro","tcp -h 127.0.0.1 -p 0");
            var p=a.add(s,Util.stringToIdentity("RegistroServicios")); a.activate();
            var remoto=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(p.toString()));
            var uno=p.ice_identity(Util.stringToIdentity("uno")); var dos=p.ice_identity(Util.stringToIdentity("dos"));
            remoto.registrar("tipo","1",uno); remoto.registrar("tipo","1",uno); remoto.registrar("tipo","2",dos);
            assertEquals(2,remoto.localizarTodos("tipo").length); assertEquals(2,s.registrados());
            assertEquals(uno,remoto.localizar("tipo")); assertEquals(dos,remoto.localizar("tipo"));
            assertEquals(uno,remoto.localizar("tipo")); remoto.retirar("tipo","1");
            assertEquals(dos,remoto.localizar("tipo")); remoto.retirar("tipo","2");
            assertThrows(ServicioNoDisponible.class,()->remoto.localizar("tipo"));
            assertThrows(ServicioNoDisponible.class,()->remoto.localizar(""));
            assertEquals(2,s.noDisponibles());
        }
    }
    @Test void latidoRenuevaYExpiracionUsaRelojInyectado() throws Exception {
        var reloj=new AtomicLong(10);
        try(var com=Util.initialize();var cliente=Util.initialize()) {
            var s=new RegistroServiciosI(100,reloj::get);
            var a=com.createObjectAdapterWithEndpoints("Reg","tcp -h 127.0.0.1 -p 0");
            var p=a.add(s,Util.stringToIdentity("RegistroServicios")); a.activate();
            var remoto=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(p.toString()));
            remoto.registrar("tipo","1",p); reloj.set(80); remoto.registrar("tipo","1",p);
            reloj.set(120); assertNotNull(remoto.localizar("tipo"));
            reloj.set(180); assertEquals(0,remoto.localizarTodos("tipo").length); assertEquals(1,s.purgados());
        }
    }
}
