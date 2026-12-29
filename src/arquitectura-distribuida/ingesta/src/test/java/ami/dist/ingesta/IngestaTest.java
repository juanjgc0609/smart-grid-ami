package ami.dist.ingesta;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import ami.comun.eventos.CodigosEvento;
import ami.comun.persistencia.*;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.Util;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.*;

@Timeout(20)
class IngestaTest {
    private static final class Entorno implements AutoCloseable {
        final Communicator servidor,cliente;
        final ObjectAdapter adaptador;
        final List<MensajeCola> mensajes=new CopyOnWriteArrayList<>();
        final RepositorioMemoria memoria=new RepositorioMemoria();
        final MetricasIngesta metricas=new MetricasIngesta();
        final Encolador cola;
        final RepositorioRemoto repo;
        final IngestaPrx ingesta;
        final ReceptorConfiablePrx confiable;
        volatile boolean llena,caeNormal;
        Entorno() {
            var init=new InitializationData();init.properties=Util.createProperties();init.properties.setProperty("Ice.ThreadPool.Server.Size","4");
            servidor=Util.initialize(init);cliente=Util.initialize();
            adaptador=servidor.createObjectAdapterWithEndpoints("Prueba","tcp -h 127.0.0.1 -p 0");
            var servicios=new HashMap<String,ObjectPrx>();
            var colaPrx=adaptador.add(new ColaDatagramas() {
                public void encolar(MensajeCola m,Current c) throws ColaLlena { if(llena) throw new ColaLlena("prueba");
                    if(caeNormal && m.prioridad==Prioridad.PrioridadNormal) throw new IllegalStateException("prueba: cola cae"); // el cliente la ve como LocalException
                    mensajes.add(m);  }
                public MensajeCola[] tomar(int max,int espera,Current c) { return new MensajeCola[0]; }
                public int profundidad(Current c) { return mensajes.size(); }
            },Util.stringToIdentity("ColaDatagramas"));
            servicios.put("ColaDatagramas",colaPrx);
            servicios.put("RepositorioDatosRed",adaptador.add(new RepositorioDatosRedI(memoria),Util.stringToIdentity("RepositorioDatosRed")));
            var reg=adaptador.add(new RegistroServicios() {
                public void registrar(String t,String id,ObjectPrx p,Current c) { servicios.put(t,p); }
                public void retirar(String t,String id,Current c) { servicios.remove(t); }
                public ObjectPrx localizar(String t,Current c) throws ServicioNoDisponible { var p=servicios.get(t);if(p==null) throw new ServicioNoDisponible(t);return p; }
                public ObjectPrx[] localizarTodos(String t,Current c) { return new ObjectPrx[0]; }
            },Util.stringToIdentity("RegistroServicios"));
            adaptador.activate();
            var registro=RegistroServiciosPrx.uncheckedCast(cliente.stringToProxy(reg.toString()));
            cola=new Encolador(new Localizador<>(registro,"ColaDatagramas",ColaDatagramasPrx::uncheckedCast,30,1000));
            repo=new RepositorioRemoto(new Localizador<>(registro,"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast,30,1000));
            var codigos=new CodigosEvento();
            var pi=adaptador.add(new ReceptorDatagramasI(cola,codigos,metricas,2),Util.stringToIdentity("Ingesta"));
            var pc=adaptador.add(new ReceptorConfiableI(repo,cola,codigos,metricas),Util.stringToIdentity("ReceptorConfiable"));
            ingesta=IngestaPrx.uncheckedCast(cliente.stringToProxy(pi.toString()));
            confiable=ReceptorConfiablePrx.uncheckedCast(cliente.stringToProxy(pc.toString()));
        }
        public void close() { cliente.destroy();servidor.destroy(); }
    }
    static Lectura lectura(String codigo) { return new Lectura("M","T",1,120,1,1,codigo,2); }
    static SenalCritica senal() { return new SenalCritica("corrida-M-1","M",1,lectura("LAST_GASP")); }
    @Test void datagramasSeValidanSeparanYCuentanTrasEncolar() throws Exception {
        try(var e=new Entorno()) {
            var mala=lectura("NORMAL");mala.meterId="";
            assertEquals(2,e.ingesta.recibirLote("corrida",new Lectura[]{lectura("NORMAL"),mala,lectura("LAST_GASP")}));
            assertEquals(Prioridad.PrioridadAlta,e.mensajes.get(0).prioridad);
            assertEquals(2,e.metricas.encoladas.get());assertEquals(1,e.metricas.rechazadasInvalidas.get());
            e.llena=true;assertEquals(0,e.ingesta.recibirLote("corrida",new Lectura[]{lectura("NORMAL")}));
            assertEquals(1,e.metricas.rechazadasColaLlena.get());
        }
    }
    @Test void loteConAltasEncoladasYNormalesFallidasSoloCuentaLasNoEncoladas() {
        try(var e=new Entorno()) {
            e.caeNormal=true;
            assertThrows(ErrorAmi.class,()->e.ingesta.recibirLote("corrida",new Lectura[]{lectura("LAST_GASP"),lectura("NORMAL"),lectura("NORMAL")}));
            assertEquals(1,e.mensajes.size());assertEquals(1,e.metricas.encoladas.get());
            assertEquals(1,e.metricas.lotesFallidos.get());assertEquals(2,e.metricas.lecturasEnLotesFallidos.get());
        }
    }
    @Test void recuperadorEsperaEntreReencoladosYAbandonaTrasMaxIntentos() throws Exception {
        try(var e=new Entorno();var r=new RecuperadorInbox(e.repo,e.cola,e.metricas,10,2,2)) {
            e.llena=true;e.confiable.entregar("corrida",new SenalCritica[]{senal()});e.llena=false;
            r.pasada();assertEquals(0,e.mensajes.size());   // 1a observacion
            r.pasada();assertEquals(1,e.mensajes.size());   // reencolado 1
            r.pasada();assertEquals(1,e.mensajes.size());   // espera (1 de 2)
            r.pasada();assertEquals(2,e.mensajes.size());   // reencolado 2
            assertTrue(r.idsAbandonados().isEmpty());       // aun no se abandona
            r.pasada();r.pasada();                          // espera y luego abandono
            assertEquals(2,e.mensajes.size());assertEquals(1,e.metricas.criticasAbandonadas.get());
            assertEquals(List.of(senal().idMensaje),r.idsAbandonados());
            r.pasada();assertEquals(1,e.metricas.criticasAbandonadas.get());assertEquals(1,r.idsSeguidos());
            e.memoria.marcarProcesadas(new String[]{senal().idMensaje});
            r.pasada();assertEquals(0,r.idsSeguidos()); // el mapa no crece
            assertTrue(r.idsAbandonados().isEmpty());       // ya procesada: deja de figurar como abandonada
        }
    }
    @Test void abandonadasNoTapanLasCriticasNuevas() throws Exception {
        try(var e=new Entorno();var r=new RecuperadorInbox(e.repo,e.cola,e.metricas,2,1,1,50)) {
            e.llena=true;
            for(int i=1;i<=2;i++) e.confiable.entregar("corrida",new SenalCritica[]{new SenalCritica("corrida-M-"+i,"M",i,lectura("LAST_GASP"))});
            e.llena=false;
            r.pasada();r.pasada();r.pasada(); // 1a observacion, reencolado, abandono de las 2 (maximo=2)
            assertEquals(2,e.metricas.criticasAbandonadas.get());
            int antes=e.mensajes.size();
            e.llena=true;e.confiable.entregar("corrida",new SenalCritica[]{new SenalCritica("corrida-M-3","M",3,lectura("LAST_GASP"))});e.llena=false;
            r.pasada();r.pasada(); // la nueva queda fuera de pendientesBandeja(2) pero dentro de la ventana ampliada
            assertEquals(antes+1,e.mensajes.size());assertEquals("corrida-M-3",e.mensajes.get(antes).idMensaje);
            assertEquals(2,e.metricas.criticasAbandonadas.get());
        }
    }
    @Test void criticaProcesadaSeConfirmaSinReencolar() throws Exception {
        try(var e=new Entorno()) {
            assertArrayEquals(new String[]{senal().idMensaje},e.confiable.entregar("corrida",new SenalCritica[]{senal()}));
            assertEquals(1,e.mensajes.size());
            e.memoria.marcarProcesadas(new String[]{senal().idMensaje});
            assertEquals(1,e.confiable.entregar("corrida",new SenalCritica[]{senal()}).length);
            assertEquals(1,e.mensajes.size());assertEquals(1,e.metricas.criticasYaProcesadas.get());
        }
    }
    @Test void colaLlenaNoImpideAckDurableYRecuperadorNecesitaDosPasadas() throws Exception {
        try(var e=new Entorno();var recuperador=new RecuperadorInbox(e.repo,e.cola,e.metricas,10,6,5)) {
            e.llena=true;assertEquals(1,e.confiable.entregar("corrida",new SenalCritica[]{senal()}).length);
            assertEquals(1,e.memoria.pendientesBandeja(10).length);assertEquals(0,e.mensajes.size());
            e.llena=false;recuperador.pasada();assertEquals(0,e.mensajes.size());
            recuperador.pasada();assertEquals(1,e.mensajes.size());assertEquals("corrida",e.mensajes.get(0).idCorrida);
            assertEquals(1,e.metricas.criticasReencoladas.get());
        }
    }
    @Test void repositorioCaidoNuncaConfirma() {
        try(var e=new Entorno()) {
            e.adaptador.remove(Util.stringToIdentity("RepositorioDatosRed"));
            assertThrows(ErrorAmi.class,()->e.confiable.entregar("corrida",new SenalCritica[]{senal()}));
            assertEquals(0,e.metricas.criticasConfirmadas.get());assertEquals(0,e.mensajes.size());
        }
    }
    @Test void invalidaSeConfirmaParaNoReintentarEternamente() throws Exception {
        try(var e=new Entorno()) {
            var s=senal();s.lectura.voltajeRms=Double.NaN;
            assertEquals(1,e.confiable.entregar("corrida",new SenalCritica[]{s}).length);
            assertEquals(0,e.memoria.pendientesBandeja(10).length);assertEquals(1,e.metricas.rechazadasInvalidas.get());
        }
    }
}
