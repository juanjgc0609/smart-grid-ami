package ami.dist.eventos;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import ami.comun.persistencia.*;
import ami.comun.eventos.*;
import ami.comun.dominio.MapaTopologia;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.Util;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

@Timeout(20)
class ProcesadorTest {
    static Topologia topologia() { return new Topologia(new Circuito[]{new Circuito("C","C","S","Z",13)},new Transformador[]{new Transformador("T","C","MACRO",50,0,0,"")},new Medidor[]{new Medidor("M","T","",0,0,1)}); }
    static Lectura lectura(String codigo,long ts) { return new Lectura("M","T",ts,120,1,1,codigo,1); }
    static MensajeCola mensaje(String id,String codigo,long ts) { return new MensajeCola(Prioridad.PrioridadAlta,"corrida",id,new Lectura[]{lectura(codigo,ts)},1); }
    static final class Entorno implements AutoCloseable {
        final Communicator servidor,cliente;
        final MetricasProcesador metricas=new MetricasProcesador();
        final List<EstadoTransformador[]> publicados=new CopyOnWriteArrayList<>();
        final RepositorioMemoria memoria;
        final RepositorioRemoto repo;
        final PublicadorCambios publicador;
        final ConsumidorCola consumidor;
        final BlockingQueue<MensajeCola> cola=new LinkedBlockingQueue<>();
        final CountDownLatch tomado=new CountDownLatch(1),publicado=new CountDownLatch(1);
        final AtomicInteger criticas=new AtomicInteger();
        volatile boolean fallaEstado,fallaPublicar,pierdeAckCritico,fallaLecturas;
        Entorno() {
            var d=new InitializationData();d.properties=Util.createProperties();d.properties.setProperty("Ice.ThreadPool.Server.Size","4");
            servidor=Util.initialize(d);
            var dc=new InitializationData();dc.properties=Util.createProperties();dc.properties.setProperty("Ice.RetryIntervals","-1");
            cliente=Util.initialize(dc);
            memoria=new RepositorioMemoria() {
                @Override public void guardarLecturas(String id,Lectura[] l) { if(fallaLecturas) throw new IllegalStateException("prueba lecturas");super.guardarLecturas(id,l); }
                @Override public void guardarEstados(EstadoTransformador[] e) { if(fallaEstado) throw new IllegalStateException("prueba estados");super.guardarEstados(e); }
            };
            var a=servidor.createObjectAdapterWithEndpoints("Prueba","tcp -h 127.0.0.1 -p 0");var servicios=new HashMap<String,ObjectPrx>();
            servicios.put("RepositorioDatosRed",a.add(new RepositorioDatosRedI(memoria) {
                @Override public int guardarEventosCriticos(String id,EventoRed[] e,String[] ids,Current c) throws ErrorAmi {
                    criticas.incrementAndGet();int n=super.guardarEventosCriticos(id,e,ids,c);
                    if(pierdeAckCritico) throw new com.zeroc.Ice.ConnectionLostException();return n;
                }
            },Util.stringToIdentity("RepositorioDatosRed")));
            servicios.put("PublicadorEstado",a.add((PublicadorEstado)(e,c)->{
                if(fallaPublicar) throw new com.zeroc.Ice.ConnectionLostException();publicados.add(e);publicado.countDown();
            },Util.stringToIdentity("PublicadorEstado")));
            servicios.put("ColaDatagramas",a.add(new ColaDatagramas() {
                public void encolar(MensajeCola m,Current c) { cola.add(m); }
                public MensajeCola[] tomar(int max,int espera,Current c) {
                    try { var m=cola.poll(espera,TimeUnit.MILLISECONDS);if(m!=null) { tomado.countDown();return new MensajeCola[]{m}; } }
                    catch(InterruptedException e) { Thread.currentThread().interrupt(); }return new MensajeCola[0];
                }
                public int profundidad(Current c) { return cola.size(); }
            },Util.stringToIdentity("ColaDatagramas")));
            var reg=a.add(new RegistroServicios() {
                public void registrar(String t,String id,ObjectPrx p,Current c) { servicios.put(t,p); }
                public void retirar(String t,String id,Current c) { servicios.remove(t); }
                public ObjectPrx localizar(String t,Current c) { return servicios.get(t); }
                public ObjectPrx[] localizarTodos(String t,Current c) { return new ObjectPrx[0]; }
            },Util.stringToIdentity("RegistroServicios"));a.activate();
            var registro=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(reg.toString()));
            repo=new RepositorioRemoto(new Localizador<>(registro,"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast,30,1000));
            publicador=new PublicadorCambios(repo,new Localizador<>(registro,"PublicadorEstado",PublicadorEstadoPrx::uncheckedCast,30,1000),metricas,20);
            var codigos=new CodigosEvento();consumidor=new ConsumidorCola(new Localizador<>(registro,"ColaDatagramas",ColaDatagramasPrx::uncheckedCast,30,1000),repo,codigos,
                new ReglasEstado(new MapaTopologia(topologia()),codigos,300000),publicador,metricas,1,8,50,1000);
        }
        public void close() { consumidor.close();publicador.close();cliente.destroy();servidor.destroy(); }
    }
    @Test void criticaRepetidaSoloPersisteYAplicaUnaVez() throws Exception {
        try(var e=new Entorno()) {
            e.repo.registrarEnBandeja("corrida",new SenalCritica[]{new SenalCritica("id","M",1,lectura("LAST_GASP",1))});
            e.consumidor.procesar(new MensajeCola[]{mensaje("id","LAST_GASP",1),mensaje("id","LAST_GASP",1)});
            assertTrue(e.publicador.publicarPendientes());assertEquals(1,e.metricas.eventosCriticosInsertados.get());
            assertEquals(1,e.metricas.criticasDuplicadasDescartadas.get());assertEquals(1,e.memoria.lecturasGuardadas());assertEquals(1,e.publicados.size());
        }
    }
    @Test void publicaAunqueGuardarEstadosFalleYRespetaOrden() {
        try(var e=new Entorno()) {
            e.fallaEstado=true;
            e.consumidor.procesar(new MensajeCola[]{mensaje("","VOLTAGE_SAG",1)});
            e.consumidor.procesar(new MensajeCola[]{mensaje("","TAMPER_ALARM",2)});
            assertTrue(e.publicador.publicarPendientes());assertTrue(e.publicador.publicarPendientes());
            assertEquals(EstadoOperativo.Alerta,e.publicados.get(0)[0].estado);assertEquals(EstadoOperativo.Critico,e.publicados.get(1)[0].estado);
            assertEquals(2,e.metricas.lecturasPersistidas.get());
        }
    }
    @Test void falloDePublicacionConservaUltimoCambioYRecupera() {
        try(var e=new Entorno()) {
            e.fallaPublicar=true;e.consumidor.procesar(new MensajeCola[]{mensaje("","VOLTAGE_SAG",1)});
            assertFalse(e.publicador.publicarPendientes());
            e.consumidor.procesar(new MensajeCola[]{mensaje("","LAST_GASP",2)});assertFalse(e.publicador.publicarPendientes());
            e.fallaPublicar=false;assertTrue(e.publicador.publicarPendientes());
            assertEquals(1,e.publicados.size());assertEquals(EstadoOperativo.SinServicio,e.publicados.get(0)[0].estado);
            assertEquals(2,e.metricas.publicacionesFallidas.get());
        }
    }
    @Test void ackCriticoPerdidoNoReintentaNiInterpretaCeroComoDuplicado() throws Exception {
        try(var e=new Entorno()) {
            e.repo.registrarEnBandeja("corrida",new SenalCritica[]{new SenalCritica("id","M",1,lectura("LAST_GASP",1))});
            e.pierdeAckCritico=true;e.consumidor.procesar(new MensajeCola[]{mensaje("id","LAST_GASP",1)});
            assertEquals(1,e.criticas.get());assertEquals(1,e.metricas.lotesFallidos.get());
            assertEquals(0,e.metricas.criticasDuplicadasDescartadas.get());assertEquals(0,e.publicados.size());
        }
    }
    @Test void criticaAplicaEstadoAunqueFalleGuardarLecturas() throws Exception {
        try(var e=new Entorno()) {
            e.repo.registrarEnBandeja("corrida",new SenalCritica[]{new SenalCritica("id","M",1,lectura("LAST_GASP",1))});
            e.fallaLecturas=true;e.consumidor.procesar(new MensajeCola[]{mensaje("id","LAST_GASP",1)});
            assertTrue(e.publicador.publicarPendientes());
            assertEquals(1,e.publicados.size());assertEquals(EstadoOperativo.SinServicio,e.publicados.get(0)[0].estado);
            assertEquals(1,e.metricas.eventosCriticosInsertados.get());assertEquals(1,e.metricas.lecturasNoGuardadas.get());
            assertEquals(0,e.metricas.lecturasPersistidas.get());assertEquals(0,e.memoria.pendientesBandeja(10).length);
        }
    }
    @Test void mensajeInvalidoSeCuentaYElSiguienteSeProcesa() {
        try(var e=new Entorno()) {
            // NORMAL no genera evento: una "critica" con ese codigo es un error permanente (IllegalArgumentException).
            e.consumidor.procesar(new MensajeCola[]{mensaje("malo","NORMAL",1),mensaje("","VOLTAGE_SAG",2)});
            assertEquals(1,e.metricas.mensajesInvalidos.get());assertEquals(0,e.metricas.lotesFallidos.get());
            assertEquals(1,e.metricas.lecturasPersistidas.get());
        }
    }
    @Test void hilosConsumenYPublicanPorIceReal() throws Exception {
        try(var e=new Entorno()) {
            e.publicador.iniciar();e.consumidor.iniciar();e.cola.add(mensaje("","VOLTAGE_SAG",1));
            assertTrue(e.tomado.await(2,TimeUnit.SECONDS));assertTrue(e.publicado.await(3,TimeUnit.SECONDS));
            assertEquals(1,e.metricas.lecturasPersistidas.get());
        }
    }
}
