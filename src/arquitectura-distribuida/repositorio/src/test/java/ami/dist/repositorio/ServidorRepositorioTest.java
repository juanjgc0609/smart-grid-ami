package ami.dist.repositorio;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.ice.ArranqueServicio;
import ami.comun.persistencia.RepositorioMemoria;
import com.zeroc.Ice.Util;
import org.junit.jupiter.api.Test;

class ServidorRepositorioTest {
    @Test void publicaBandejaBalanceYCuentaDespuesDeGuardarPorTcp() throws Exception {
        var p=Util.createProperties(); p.setProperty("Repositorio.Endpoints","tcp -h 127.0.0.1 -p 0"); p.setProperty("Ami.ResumenSeg","0");
        try(var s=new ArranqueServicio("repositorio","Repositorio",p);var cliente=Util.initialize()) {
            var memoria=new RepositorioMemoria(); var contadores=ServidorRepositorio.publicar(s,memoria); s.activar();
            var remoto=RepositorioDatosRedPrx.uncheckedCast(cliente.stringToProxy(s.adaptador().createProxy(Util.stringToIdentity("RepositorioDatosRed")).toString()));
            var l=new Lectura("M","T",1,120,1,1,"LAST_GASP",2);
            assertArrayEquals(new String[]{"id"},remoto.registrarEnBandeja("corrida",new SenalCritica[]{new SenalCritica("id","M",1,l)}));
            assertEquals(1,remoto.pendientesBandeja(10).length);
            var e=new EventoRed("M","T",1,"LAST_GASP","CORTE",1,"id",2);
            assertEquals(1,remoto.guardarEventosCriticos("corrida",new EventoRed[]{e},new String[]{"id"}));
            assertEquals(0,remoto.guardarEventosCriticos("corrida",new EventoRed[]{e},new String[]{"id"}));
            assertEquals(0,remoto.pendientesBandeja(10).length);
            remoto.guardarLecturas("corrida",new Lectura[]{l}); assertEquals(1,contadores.lecturasGuardadas()); assertEquals(1,contadores.criticosInsertados());
            var r=new ResultadoAnalitica(); r.idCorrida="balance";
            var b=new BalanceTransformador(); b.transformerId="T"; b.circuitId="C"; b.clasificacion="NORMAL"; b.mes=2;
            r.porTransformador=new BalanceTransformador[]{b}; remoto.guardarResultado(r,1234);
            assertEquals(1,remoto.consultarBalance("balance",2).length); assertEquals(0,remoto.consultarBalance("balance",1).length);
        }
    }
}
