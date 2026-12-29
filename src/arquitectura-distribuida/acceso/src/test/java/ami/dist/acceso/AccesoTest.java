package ami.dist.acceso;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import ami.comun.persistencia.*;
import ami.comun.seguridad.*;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.Util;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

@Timeout(20)
class AccesoTest {
    static final class Entorno implements AutoCloseable {
        final Communicator servidor,cliente;
        final AtomicLong reloj=new AtomicLong(1000);
        final AtomicInteger llamadasAnalitica=new AtomicInteger();
        final GestorSesionPrx gestor;
        final ServicioEstadoRedPrx estado;
        final ServicioAnaliticaPrx analitica;
        final AdministradorAccesos accesos;
        final AtomicReference<String[]> zonasRecibidas=new AtomicReference<>();
        final AtomicInteger llamadasConsulta=new AtomicInteger();
        final AtomicReference<String[]> zonasConsulta=new AtomicReference<>();
        final ObjectAdapter adaptador;
        final ConsultaExternaPrx consulta;
        Entorno() {
            var d=new InitializationData();d.properties=Util.createProperties();d.properties.setProperty("Ice.ThreadPool.Server.Size","4");
            servidor=Util.initialize(d);cliente=Util.initialize();
            var a=servidor.createObjectAdapterWithEndpoints("Prueba","tcp -h 127.0.0.1 -p 0");var servicios=new HashMap<String,ObjectPrx>();
            var memoria=new RepositorioMemoria();memoria.sembrarUsuariosDemo(List.of("Z1"));
            servicios.put("RepositorioDatosRed",a.add(new RepositorioDatosRedI(memoria),Util.stringToIdentity("RepositorioDatosRed")));
            servicios.put("ServicioEstadoRed.Interno",a.add(new ServicioEstadoRed() {
                public EstadoTransformador[] suscribir(Credencial c,ObservadorEstadoPrx o,Current actual) { return consultarEstado(c,actual); }
                public void cancelar(ObservadorEstadoPrx o,Current actual) { }
                public EstadoTransformador[] consultarEstado(Credencial c,Current actual) {
                    zonasRecibidas.set(c.zonas);
                    return new EstadoTransformador[]{new EstadoTransformador("T","C",c.zonas[0],EstadoOperativo.Normal,"NORMAL",0,0)};
                }
            },Util.stringToIdentity("InternoEstado")));
            servicios.put("ServicioAnalitica.Interno",a.add(new ServicioAnalitica() {
                public ResultadoAnalitica ejecutarBalanceAnual(Credencial c,ParametrosAnalitica p,Current actual) {
                    llamadasAnalitica.incrementAndGet();return new ResultadoAnalitica();
                }
                public BalanceTransformador[] consultarBalance(Credencial c,String id,int mes,Current actual) { llamadasAnalitica.incrementAndGet();return new BalanceTransformador[0]; }
            },Util.stringToIdentity("InternoAnalitica")));
            // R14: RealSubject falso de la consulta externa (cuenta llamadas y guarda las zonas que le llegan)
            servicios.put("ConsultaExterna.Interno",a.add(new ConsultaExterna() {
                public IndiceCalidad[] consultarIndices(Credencial c,String z,int d,int h,Current actual) {
                    llamadasConsulta.incrementAndGet();zonasConsulta.set(c.zonas);
                    return new IndiceCalidad[]{new IndiceCalidad(z,d,100,90,10,1,2,3)};
                }
                public ConsumoMensual[] consultarHistorialConsumo(Credencial c,String z,int d,int h,Current actual) {
                    llamadasConsulta.incrementAndGet();zonasConsulta.set(c.zonas);
                    return new ConsumoMensual[]{new ConsumoMensual("T",d,90,8,10)};
                }
            },Util.stringToIdentity("InternoConsulta")));
            var reg=a.add(new RegistroServicios() {
                public void registrar(String t,String id,ObjectPrx p,Current c) { servicios.put(t,p); }
                public void retirar(String t,String id,Current c) { servicios.remove(t); }
                public ObjectPrx localizar(String t,Current c) { return servicios.get(t); }
                public ObjectPrx[] localizarTodos(String t,Current c) { return new ObjectPrx[0]; }
            },Util.stringToIdentity("RegistroServicios"));a.activate();
            var registro=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(reg.toString()));
            var repo=new RepositorioRemoto(new Localizador<>(registro,"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast,30,1000));
            var sesiones=new GestorSesiones(repo,100,reloj::get);accesos=new AdministradorAccesos(new ControlAcceso(sesiones));
            var pg=a.add(new GestorSesionI(sesiones,accesos),Util.stringToIdentity("GestorSesion"));
            var pe=a.add(new ProxyAccesoEstadoRed(accesos,new Localizador<>(registro,"ServicioEstadoRed.Interno",ServicioEstadoRedPrx::uncheckedCast,30,1000)),Util.stringToIdentity("ServicioEstadoRed"));
            var pa=a.add(new ProxyAccesoAnalitica(accesos,new Localizador<>(registro,"ServicioAnalitica.Interno",ServicioAnaliticaPrx::uncheckedCast,30,1000)),Util.stringToIdentity("ServicioAnalitica"));
            var pc=a.add(new ProxyAccesoConsultaExterna(accesos,new Localizador<>(registro,"ConsultaExterna.Interno",ConsultaExternaPrx::uncheckedCast,30,1000)),Util.stringToIdentity("ConsultaExterna"));
            adaptador=a;consulta=ConsultaExternaPrx.uncheckedCast(cliente.stringToProxy(pc.toString()));
            gestor=GestorSesionPrx.uncheckedCast(cliente.stringToProxy(pg.toString()));estado=ServicioEstadoRedPrx.uncheckedCast(cliente.stringToProxy(pe.toString()));analitica=ServicioAnaliticaPrx.uncheckedCast(cliente.stringToProxy(pa.toString()));
        }
        public void close() { cliente.destroy();servidor.destroy(); }
    }
    @Test void zonasAlteradasSeSustituyenPorLasDeSesion() throws Exception {
        try(var e=new Entorno()) {
            var s=e.gestor.iniciarSesion("operador01","operador01");
            var foto=e.estado.consultarEstado(new Credencial(s.token,new String[]{"Z2"}));
            assertEquals("Z1",foto[0].zona);assertArrayEquals(new String[]{"Z1"},e.zonasRecibidas.get());
            e.gestor.cerrarSesion(s.token);assertThrows(AccesoDenegado.class,()->e.estado.consultarEstado(new Credencial(s.token,new String[]{"Z1"})));
        }
    }
    @Test void rolInsuficienteNoLlegaAlSujeto() throws Exception {
        try(var e=new Entorno()) {
            var s=e.gestor.iniciarSesion("operador01","operador01");
            assertThrows(AccesoDenegado.class,()->e.analitica.ejecutarBalanceAnual(new Credencial(s.token,new String[0]),new ParametrosAnalitica(1,12,new String[0],1)));
            assertEquals(0,e.llamadasAnalitica.get());assertEquals(1,e.accesos.accesosDenegados());
        }
    }
    @Test void sesionVencidaSeRechazaSinDormir() throws Exception {
        try(var e=new Entorno()) {
            var s=e.gestor.iniciarSesion("operador01","operador01");e.reloj.addAndGet(101);
            assertThrows(AccesoDenegado.class,()->e.estado.consultarEstado(new Credencial(s.token,new String[]{"Z1"})));
            assertNull(e.zonasRecibidas.get());
        }
    }
    @Test void analistaPuedeConsultarYEjecutar() throws Exception {
        try(var e=new Entorno()) {
            var s=e.gestor.iniciarSesion("analista01","analista01");var c=new Credencial(s.token,new String[0]);
            assertEquals(0,e.analitica.consultarBalance(c,"corrida",1).length);
            assertNotNull(e.analitica.ejecutarBalanceAnual(c,new ParametrosAnalitica(1,12,new String[0],1)));
            assertEquals(2,e.llamadasAnalitica.get());
        }
    }
}
