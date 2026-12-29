package ami.dist.analitica;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.analitica.*;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.*;
import ami.comun.ice.Localizador;
import ami.comun.muestra.GeneradorMuestra;
import ami.comun.persistencia.*;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.Util;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(240)
class MaestroTest {
    /** Trabajadores de prueba independientes del modulo trabajador; calculan con el mismo dominio comun. */
    static final class Entorno implements AutoCloseable {
        final Communicator servidor,cliente;
        final ExecutorService workers=Executors.newFixedThreadPool(2);
        final MaestroAnaliticaI maestro=new MaestroAnaliticaI();
        final ServicioAnaliticaPrx analitica;
        final MaestroAnaliticaPrx callback;
        final RepositorioMemoria memoria=new RepositorioMemoria();
        Entorno(Path datos,Path indice,ConfigAnalitica config,boolean fallar) { this(datos,indice,config,fallar,0); }
        /** Los primeros "rotos" trabajadores simulan un proceso muerto: iniciar lanza ConnectionRefusedException. */
        Entorno(Path datos,Path indice,ConfigAnalitica config,boolean fallar,int rotos) {
            var d=new InitializationData();d.properties=Util.createProperties();d.properties.setProperty("Ice.ThreadPool.Server.Size","8");
            servidor=Util.initialize(d);cliente=Util.initialize();
            memoria.cargarTopologia(LectorTopologiaCsv.leer(datos));
            var a=servidor.createObjectAdapterWithEndpoints("Prueba","tcp -h 127.0.0.1 -p 0");
            var mp=a.add(maestro,Util.stringToIdentity("MaestroAnalitica"));
            var rp=a.add(new RepositorioDatosRedI(memoria),Util.stringToIdentity("RepositorioDatosRed"));
            var lista=new ArrayList<ObjectPrx>();
            for(int i=0;i<2;i++) {
                String nombre="w"+i;
                final boolean roto=i<rotos;
                lista.add(a.add((TrabajadorAnalitica)(id,prx,c)->{
                    if(roto) throw new com.zeroc.Ice.ConnectionRefusedException();
                    workers.execute(()->{
                    var m=prx.ice_collocationOptimized(false); // callbacks TCP aun al alojarlos en la misma JVM
                    var calculador=new CalculadorBalance(config);
                    while(true) {
                        var lote=m.pedirTareas(id,nombre,1);if(lote.length==0) return;
                        for(var t:lote) {
                            try {
                                if(fallar) throw new IllegalStateException("fallo definitivo de prueba");
                                var balances=calculador.procesar(t,datos.resolve(ArchivosDataset.TELEMETRIA));
                                m.entregarResultado(id,nombre,t.idTarea,balances.toArray(BalanceTransformador[]::new),0);
                                m.entregarResultado(id,nombre,t.idTarea,balances.toArray(BalanceTransformador[]::new),0); // duplicado
                            } catch(Exception e) { m.reportarFallo(id,nombre,t.idTarea,e.getMessage());return; }
                        }
                    }
                    });
                },Util.stringToIdentity(nombre)));
            }
            var reg=a.add(new RegistroServicios() {
                public void registrar(String t,String id,ObjectPrx p,Current c) { }
                public void retirar(String t,String id,Current c) { }
                public ObjectPrx localizar(String t,Current c) { return rp; }
                public ObjectPrx[] localizarTodos(String t,Current c) { return lista.toArray(ObjectPrx[]::new); }
            },Util.stringToIdentity("RegistroServicios"));a.activate();
            var registro=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(reg.toString()));
            callback=MaestroAnaliticaPrx.uncheckedCast(cliente.stringToProxy(mp.toString()));
            var repo=new RepositorioRemoto(new Localizador<>(registro,"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast,30,2000));
            var servicio=new ServicioAnaliticaI(maestro,callback,new Localizador<>(registro,"TrabajadorAnalitica",TrabajadorAnaliticaPrx::uncheckedCast,30,2000),repo,datos,indice,config,1,60,0,0.01);
            var sp=a.add(servicio,Util.stringToIdentity("ServicioAnalitica"));
            analitica=ServicioAnaliticaPrx.uncheckedCast(cliente.stringToProxy(sp.toString())).ice_invocationTimeout(-1);
        }
        public void close() {
            maestro.close();workers.shutdown();
            try { assertTrue(workers.awaitTermination(5,TimeUnit.SECONDS)); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            cliente.destroy();servidor.destroy();
        }
    }
    static void generar(Path datos,Path indice,boolean m2) throws Exception {
        var p=new GeneradorMuestra.Parametros();p.medidoresPorTransformador=3;
        p.fechaInicial=m2?LocalDate.of(2025,1,1):LocalDate.of(2025,1,31);p.dias=m2?60:2;
        p.metodoEnergia=MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR;
        GeneradorMuestra.generar(datos,p);new ConstructorIndice(datos.resolve(ArchivosDataset.TELEMETRIA),indice).construir();
    }
    @Test void plazoAgotadoNoDevuelveParcialesYFalloPuedeReencolar() throws Exception {
        var tarea=new TareaBalance("t","T","C","MACRO",1,1,0,new Segmento[0],"ULTIMA_MENOS_PRIMERA");
        var corrida=new CorridaAnalitica(List.of(tarea),1);
        assertEquals(1,corrida.pedir("uno",1).length);
        assertTrue(corrida.fallar("uno","t","recuperable"));
        assertEquals(1,corrida.reencoladas());assertEquals(1,corrida.pedir("dos",1).length);
        assertThrows(ErrorAmi.class,()->corrida.esperar(0));
    }

    @Test void dosTrabajadoresSobreM2IgualanSecuencialFilaAFila(@TempDir Path tmp) throws Exception {
        Path datos=tmp.resolve("m2"),indice=tmp.resolve("indice");generar(datos,indice,true);
        var config=ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR);
        var secuencial=EjecutorSecuencial.ejecutar(datos,IndiceTelemetria.cargar(indice),config,1,12,null,"secuencial");
        try(var e=new Entorno(datos,indice,config,false)) {
            var resultado=e.analitica.ejecutarBalanceAnual(new Credencial("",new String[0]),new ParametrosAnalitica(1,12,new String[0],2));
            assertArrayEquals(secuencial.porTransformador,resultado.porTransformador);
            assertArrayEquals(secuencial.porCircuito,resultado.porCircuito);
            assertArrayEquals(secuencial.transformadoresCriticos,resultado.transformadoresCriticos);
            assertArrayEquals(secuencial.circuitosCriticos,resultado.circuitosCriticos);
            assertEquals(0,resultado.filasSinCuadrar);
            assertEquals(resultado.porTransformador.length,e.memoria.consultarBalance(resultado.idCorrida,0).length);
        }
    }
    @Test void referenciaMalFormadaNoPierdeLaAnaliticaYDejaMenosUno(@TempDir Path tmp) throws Exception {
        Path datos=tmp.resolve("muestra"),indice=tmp.resolve("indice");generar(datos,indice,false);
        Files.writeString(datos.resolve(ArchivosDataset.REFERENCIA),"cabecera\nesto,no,es,una,referencia\n");
        try(var e=new Entorno(datos,indice,ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA),false)) {
            var resultado=e.analitica.ejecutarBalanceAnual(new Credencial("",new String[0]),new ParametrosAnalitica(1,12,new String[0],2));
            assertEquals(-1,resultado.filasSinCuadrar);
            assertTrue(resultado.porTransformador.length>0);
            assertEquals(resultado.porTransformador.length,e.memoria.consultarBalance(resultado.idCorrida,0).length); // se guardo
        }
    }
    @Test void falloDefinitivoSePropagaYNoGuardaParcial(@TempDir Path tmp) throws Exception {
        Path datos=tmp.resolve("muestra"),indice=tmp.resolve("indice");generar(datos,indice,false);
        try(var e=new Entorno(datos,indice,ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA),true)) {
            var error=assertThrows(ErrorAmi.class,()->e.analitica.ejecutarBalanceAnual(new Credencial("",new String[0]),new ParametrosAnalitica(1,12,new String[0],2)));
            assertTrue(error.razon.contains("fallo"));
        }
    }
    @Test void trabajadorCaidoSeOmiteYLaCorridaTerminaConElSano(@TempDir Path tmp) throws Exception {
        Path datos=tmp.resolve("muestra"),indice=tmp.resolve("indice");generar(datos,indice,false);
        try(var e=new Entorno(datos,indice,ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA),false,1)) {
            var resultado=e.analitica.ejecutarBalanceAnual(new Credencial("",new String[0]),new ParametrosAnalitica(1,12,new String[0],2));
            assertTrue(resultado.porTransformador.length>0);
            assertEquals(1,resultado.trabajadores); // se pidieron 2, uno solo arranco
        }
    }
    @Test void sinNingunTrabajadorDisponibleLaCorridaFallaConErrorClaro(@TempDir Path tmp) throws Exception {
        Path datos=tmp.resolve("muestra"),indice=tmp.resolve("indice");generar(datos,indice,false);
        try(var e=new Entorno(datos,indice,ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA),false,2)) {
            var error=assertThrows(ErrorAmi.class,()->e.analitica.ejecutarBalanceAnual(new Credencial("",new String[0]),new ParametrosAnalitica(1,12,new String[0],2)));
            assertTrue(error.razon.contains("ningun trabajador"),error.razon);
        }
    }
    @Test void entregaDuplicadaYDeOtroPropietarioSeIgnoranPorTcp(@TempDir Path tmp) throws Exception {
        Path datos=tmp.resolve("muestra"),indice=tmp.resolve("indice");generar(datos,indice,false);
        try(var e=new Entorno(datos,indice,ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_PRIMERA),false)) {
            var tarea=new TareaBalance("t","T","C","MACRO",1,1,0,new Segmento[0],"ULTIMA_MENOS_PRIMERA");
            var corrida=e.maestro.crear("duplicada",List.of(tarea),0);
            assertEquals(1,e.callback.pedirTareas("duplicada","w",1).length);
            var b=new BalanceTransformador();b.transformerId="T";b.circuitId="C";b.mes=1;
            e.callback.entregarResultado("duplicada","ajeno","t",new BalanceTransformador[]{b},1);
            e.callback.entregarResultado("duplicada","w","t",new BalanceTransformador[]{b},1);
            e.callback.entregarResultado("duplicada","w","t",new BalanceTransformador[]{b},1);
            assertEquals(1,corrida.esperar(1).size());assertEquals(1,corrida.cpuMs());
        }
    }

    // --- Vigilante de tareas: se llama revisar(ahora) con reloj propio, sin sleeps ---
    private static BalanceTransformador balance() { var b=new BalanceTransformador();b.transformerId="T";b.circuitId="C";b.mes=1;return b; }
    private static TareaBalance tarea() { return new TareaBalance("t","T","C","MACRO",1,1,0,new Segmento[0],"ULTIMA_MENOS_PRIMERA"); }
    @Test void tareaVencidaSeReasignaYElResultadoDuplicadoNoSeSumaDosVeces() throws Exception {
        var maestro=new MaestroAnaliticaI();var corrida=maestro.crear("c",List.of(tarea()),0);
        var vigilante=new VigilanteTareas(maestro,3600,10,3);
        long ahora=System.currentTimeMillis();
        assertEquals(1,maestro.pedirTareas("c","w1",1,null).length);
        vigilante.revisar(ahora);                 // aun no vence
        assertEquals(0,maestro.tareasReasignadas());assertEquals(0,maestro.pedirTareas("c","w2",1,null).length);
        vigilante.revisar(ahora+11_000);          // vencida: vuelve a pendientes
        assertEquals(1,maestro.tareasReasignadas());
        assertEquals(1,maestro.pedirTareas("c","w2",1,null).length);
        maestro.entregarResultado("c","w2","t",new BalanceTransformador[]{balance()},1,null);   // el primero gana
        maestro.entregarResultado("c","w1","t",new BalanceTransformador[]{balance()},1,null);   // llega tarde: duplicado
        assertEquals(1,maestro.resultadosDuplicados());
        assertEquals(1,corrida.esperar(1).size());assertEquals(1,corrida.cpuMs());
        vigilante.close();
    }
    @Test void resultadoTardioDelPrimerTrabajadorSeAceptaYElSegundoEsDuplicado() throws Exception {
        var maestro=new MaestroAnaliticaI();var corrida=maestro.crear("c",List.of(tarea()),0);
        long ahora=System.currentTimeMillis();
        maestro.pedirTareas("c","w1",1,null);
        maestro.revisarVencidas(ahora+11_000,10_000,3);
        maestro.entregarResultado("c","w1","t",new BalanceTransformador[]{balance()},1,null);   // llega estando en pendientes
        assertEquals(1,corrida.esperar(1).size());
        assertEquals(0,maestro.pedirTareas("c","w2",1,null).length); // ya no esta pendiente
        maestro.entregarResultado("c","w2","t",new BalanceTransformador[]{balance()},1,null);
        assertEquals(1,maestro.resultadosDuplicados()); // tarea ya entregada: cualquier otro resultado es duplicado
        maestro.entregarResultado("c","w1","t",new BalanceTransformador[]{balance()},1,null);
        assertEquals(2,maestro.resultadosDuplicados());assertEquals(1,corrida.esperar(1).size());
    }
    @Test void superarMaxReintentosTerminaLaCorridaConError() throws Exception {
        var maestro=new MaestroAnaliticaI();var corrida=maestro.crear("c",List.of(tarea()),0);
        long reloj=System.currentTimeMillis();
        for(int i=0;i<2;i++) {
            assertEquals(1,maestro.pedirTareas("c","w"+i,1,null).length);
            reloj+=11_000;assertEquals(1,maestro.revisarVencidas(reloj,10_000,2));
        }
        assertEquals(1,maestro.pedirTareas("c","w9",1,null).length);
        maestro.revisarVencidas(reloj+11_000,10_000,2);   // tercer vencimiento > maximo 2
        var error=assertThrows(ErrorAmi.class,()->corrida.esperar(1));
        assertTrue(error.razon.contains("reasignaciones"));
        assertEquals(2,maestro.tareasReasignadas());
    }
}
