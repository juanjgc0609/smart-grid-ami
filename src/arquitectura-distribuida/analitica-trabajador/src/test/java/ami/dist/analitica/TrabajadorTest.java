package ami.dist.analitica;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import com.zeroc.Ice.Util;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class TrabajadorTest {
    @Test void iniciarDobleNoDuplicaHilosYUnFalloNoDetieneLaSiguienteTarea(@TempDir Path tmp) throws Exception {
        Path csv=tmp.resolve("t.csv");
        Files.writeString(csv,"meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n"
            +"MACRO,T,2025-01-01 00:00:30,120,1,10,NORMAL\nMACRO,T,2025-01-01 00:01:00,120,1,12,NORMAL\n");
        long inicio=Files.readString(csv).indexOf('\n')+1;
        var buena=new TareaBalance("buena","T","C","MACRO",1,1,0,new Segmento[]{new Segmento("MACRO",inicio,Files.size(csv))},"ULTIMA_MENOS_PRIMERA");
        var mala=buena.clone();mala.idTarea="mala";mala.metodoEnergia="INVALIDO";
        var tareas=new ConcurrentLinkedQueue<TareaBalance>();tareas.add(mala);tareas.add(buena);
        var entro=new CountDownLatch(1);var liberar=new CountDownLatch(1);var terminado=new CountDownLatch(1);
        var fallos=new AtomicInteger();var entregas=new AtomicInteger();var pedidos=new AtomicInteger();
        try(var maestroCom=Util.initialize();var workerCom=Util.initialize();var cliente=Util.initialize();var worker=new TrabajadorAnaliticaI("w",csv,1,2000)) {
            var a=maestroCom.createObjectAdapterWithEndpoints("Maestro","tcp -h 127.0.0.1 -p 0");
            var mp=a.add(new MaestroAnalitica() {
                public TareaBalance[] pedirTareas(String id,String w,int max,com.zeroc.Ice.Current c) {
                    if(pedidos.incrementAndGet()==1) { entro.countDown();try { if(!liberar.await(3,TimeUnit.SECONDS)) throw new AssertionError("no se libero pedirTareas"); } catch(InterruptedException e) { Thread.currentThread().interrupt();throw new AssertionError(e); } }
                    var t=tareas.poll();if(t==null) { terminado.countDown();return new TareaBalance[0]; }return new TareaBalance[]{t};
                }
                public void entregarResultado(String id,String w,String t,BalanceTransformador[] b,long cpu,com.zeroc.Ice.Current c) {
                    assertEquals("buena",t);assertEquals(2,b[0].energiaInyectadaKwh,1e-9);entregas.incrementAndGet();
                }
                public void reportarFallo(String id,String w,String t,String razon,com.zeroc.Ice.Current c) { assertEquals("mala",t);assertTrue(razon.contains("metodoEnergia"));fallos.incrementAndGet(); }
            },Util.stringToIdentity("MaestroAnalitica"));a.activate();
            var wa=workerCom.createObjectAdapterWithEndpoints("Trabajador","tcp -h 127.0.0.1 -p 0");var wp=wa.add(worker,Util.stringToIdentity("TrabajadorAnalitica"));wa.activate();
            var remoto=TrabajadorAnaliticaPrx.uncheckedCast(cliente.stringToProxy(wp.toString()));
            var callback=MaestroAnaliticaPrx.uncheckedCast(cliente.stringToProxy(mp.toString()));
            try { remoto.iniciar("corrida",callback);assertTrue(entro.await(2,TimeUnit.SECONDS));remoto.iniciar("corrida",callback); }
            finally { liberar.countDown(); }
            assertTrue(terminado.await(4,TimeUnit.SECONDS));assertEquals(3,pedidos.get());assertEquals(1,fallos.get());assertEquals(1,entregas.get());
            assertEquals(1,worker.tareasHechas());assertEquals(1,worker.tareasFallidas());
        } finally { liberar.countDown(); }
    }

    @Test void siFallaLaEntregaElHiloSigueIniciandoPorLaSiguienteTarea(@TempDir Path tmp) throws Exception {
        Path csv=tmp.resolve("t.csv");
        Files.writeString(csv,"meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n"
            +"MACRO,T,2025-01-01 00:00:30,120,1,10,NORMAL\nMACRO,T,2025-01-01 00:01:00,120,1,12,NORMAL\n");
        long inicio=Files.readString(csv).indexOf('\n')+1;
        var t1=new TareaBalance("t1","T","C","MACRO",1,1,0,new Segmento[]{new Segmento("MACRO",inicio,Files.size(csv))},"ULTIMA_MENOS_PRIMERA");
        var t2=t1.clone();t2.idTarea="t2";
        var tareas=new ConcurrentLinkedQueue<TareaBalance>();tareas.add(t1);tareas.add(t2);
        var terminado=new CountDownLatch(1);var soltar=new CountDownLatch(1);var intentos=new AtomicInteger();var recibidas=new ConcurrentLinkedQueue<String>();
        var props=Util.createProperties();props.setProperty("Ice.ThreadPool.Server.Size","4");var datos=new com.zeroc.Ice.InitializationData();datos.properties=props;
        try(var maestroCom=Util.initialize(datos);var workerCom=Util.initialize();var cliente=Util.initialize();var worker=new TrabajadorAnaliticaI("w",csv,1,300)) {
            var a=maestroCom.createObjectAdapterWithEndpoints("Maestro","tcp -h 127.0.0.1 -p 0");
            var mp=a.add(new MaestroAnalitica() {
                public TareaBalance[] pedirTareas(String id,String w,int max,com.zeroc.Ice.Current c) {
                    var t=tareas.poll();if(t==null) { terminado.countDown();return new TareaBalance[0]; }return new TareaBalance[]{t};
                }
                public void entregarResultado(String id,String w,String t,BalanceTransformador[] b,long cpu,com.zeroc.Ice.Current c) {
                    if(intentos.incrementAndGet()==1) { try { soltar.await(10,TimeUnit.SECONDS); } catch(InterruptedException e) { Thread.currentThread().interrupt(); } return; } // la primera no responde a tiempo: InvocationTimeout en el trabajador
                    recibidas.add(t);
                }
                public void reportarFallo(String id,String w,String t,String razon,com.zeroc.Ice.Current c) { }
            },Util.stringToIdentity("MaestroAnalitica"));a.activate();
            var wa=workerCom.createObjectAdapterWithEndpoints("Trabajador","tcp -h 127.0.0.1 -p 0");var wp=wa.add(worker,Util.stringToIdentity("TrabajadorAnalitica"));wa.activate();
            var remoto=TrabajadorAnaliticaPrx.uncheckedCast(cliente.stringToProxy(wp.toString()));
            remoto.iniciar("corrida",MaestroAnaliticaPrx.uncheckedCast(cliente.stringToProxy(mp.toString())));
            assertTrue(terminado.await(4,TimeUnit.SECONDS));
            assertEquals(java.util.List.of("t2"),new java.util.ArrayList<>(recibidas)); // t1 se perdio (la recupera el vigilante), t2 llego
        } finally { soltar.countDown(); }
    }

    /** Maestro falso con lotes programados: cada elemento es null (lanza fallo) o un lote. */
    private void corridaConGuion(Path tmp,java.util.List<Object> guion) throws Exception {
        Path csv=tmp.resolve("t.csv");
        Files.writeString(csv,"meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n"
            +"MACRO,T,2025-01-01 00:00:30,120,1,10,NORMAL\nMACRO,T,2025-01-01 00:01:00,120,1,12,NORMAL\n");
        long inicio=Files.readString(csv).indexOf('\n')+1;
        var tarea=new TareaBalance("t1","T","C","MACRO",1,1,0,new Segmento[]{new Segmento("MACRO",inicio,Files.size(csv))},"ULTIMA_MENOS_PRIMERA");
        var pasos=new ConcurrentLinkedQueue<>(guion);var entregada=new CountDownLatch(1);
        try(var maestroCom=Util.initialize();var workerCom=Util.initialize();var cliente=Util.initialize();var worker=new TrabajadorAnaliticaI("w",csv,1,2000,10,20,0)) {
            var a=maestroCom.createObjectAdapterWithEndpoints("Maestro","tcp -h 127.0.0.1 -p 0");
            var mp=a.add(new MaestroAnalitica() {
                public TareaBalance[] pedirTareas(String id,String w,int max,com.zeroc.Ice.Current c) {
                    var paso=pasos.poll();
                    if(paso==null) return new TareaBalance[0];
                    if(paso==Boolean.FALSE) throw new IllegalStateException("prueba: maestro cae"); // el cliente lo ve como UnknownException (LocalException)
                    return paso==Boolean.TRUE?new TareaBalance[]{tarea}:new TareaBalance[0];
                }
                public void entregarResultado(String id,String w,String t,BalanceTransformador[] b,long cpu,com.zeroc.Ice.Current c) { entregada.countDown(); }
                public void reportarFallo(String id,String w,String t,String razon,com.zeroc.Ice.Current c) { }
            },Util.stringToIdentity("MaestroAnalitica"));a.activate();
            var wa=workerCom.createObjectAdapterWithEndpoints("Trabajador","tcp -h 127.0.0.1 -p 0");var wp=wa.add(worker,Util.stringToIdentity("TrabajadorAnalitica"));wa.activate();
            TrabajadorAnaliticaPrx.uncheckedCast(cliente.stringToProxy(wp.toString())).iniciar("corrida",MaestroAnaliticaPrx.uncheckedCast(cliente.stringToProxy(mp.toString())));
            assertTrue(entregada.await(5,TimeUnit.SECONDS));
            worker.close();assertEquals(1,worker.tareasHechas()); // close espera al hilo: ya conto la tarea
        }
    }
    @Test void siElMaestroFallaDosVecesElTrabajadorReintentaYProcesa(@TempDir Path tmp) throws Exception {
        corridaConGuion(tmp,java.util.List.of(Boolean.FALSE,Boolean.FALSE,Boolean.TRUE));
    }
    @Test void siElLoteVienVacioElTrabajadorVuelvePedir(@TempDir Path tmp) throws Exception {
        corridaConGuion(tmp,java.util.List.of(new Object(),new Object(),Boolean.TRUE)); // vacio, vacio, tarea
    }

    /** O11: una corrida nueva libera los hilos de la anterior (que esperaban lotes vacios) y arranca sin demora. */
    @Test void iniciarOtraCorridaLiberaLosHilosDeLaAnterior(@TempDir Path tmp) throws Exception {
        Path csv=tmp.resolve("t.csv");
        Files.writeString(csv,"meter_id,transformer_id,timestamp,voltaje_rms,potencia_activa_kw,energia_acumulada_kwh,codigo_evento\n"
            +"MACRO,T,2025-01-01 00:00:30,120,1,10,NORMAL\nMACRO,T,2025-01-01 00:01:00,120,1,12,NORMAL\n");
        long inicio=Files.readString(csv).indexOf('\n')+1;
        var tarea=new TareaBalance("tB","T","C","MACRO",1,1,0,new Segmento[]{new Segmento("MACRO",inicio,Files.size(csv))},"ULTIMA_MENOS_PRIMERA");
        var pendiente=new AtomicInteger(1);var pidioA=new CountDownLatch(1);var entregadaB=new CountDownLatch(1);
        try(var maestroCom=Util.initialize();var workerCom=Util.initialize();var cliente=Util.initialize();var worker=new TrabajadorAnaliticaI("w",csv,1,2000,50,20,0)) {
            var a=maestroCom.createObjectAdapterWithEndpoints("Maestro","tcp -h 127.0.0.1 -p 0");
            var mp=a.add(new MaestroAnalitica() {
                public TareaBalance[] pedirTareas(String id,String w,int max,com.zeroc.Ice.Current c) {
                    if(id.equals("A")) { pidioA.countDown();return new TareaBalance[0]; }
                    return pendiente.getAndSet(0)==1?new TareaBalance[]{tarea}:new TareaBalance[0];
                }
                public void entregarResultado(String id,String w,String t,BalanceTransformador[] b,long cpu,com.zeroc.Ice.Current c) { if(id.equals("B")) entregadaB.countDown(); }
                public void reportarFallo(String id,String w,String t,String razon,com.zeroc.Ice.Current c) { }
            },Util.stringToIdentity("MaestroAnalitica"));a.activate();
            var wa=workerCom.createObjectAdapterWithEndpoints("Trabajador","tcp -h 127.0.0.1 -p 0");var wp=wa.add(worker,Util.stringToIdentity("TrabajadorAnalitica"));wa.activate();
            var remoto=TrabajadorAnaliticaPrx.uncheckedCast(cliente.stringToProxy(wp.toString()));
            var maestro=MaestroAnaliticaPrx.uncheckedCast(cliente.stringToProxy(mp.toString()));
            remoto.iniciar("A",maestro);assertTrue(pidioA.await(2,TimeUnit.SECONDS)); // el unico hilo de A ya esta en su espera de vacios
            remoto.iniciar("B",maestro);
            assertTrue(entregadaB.await(3,TimeUnit.SECONDS),"B no debe esperar a que A agote sus vacios (150 s)");
        }
    }
}
