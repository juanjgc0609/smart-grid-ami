package ami.dist.ingesta;
import SmartGrid.*;
import ami.comun.persistencia.RepositorioDatos;
import java.util.*;
import java.util.concurrent.*;

/**
 * Reliable Messaging: recuperador de la bandeja. Reencola una critica pendiente tras dos observaciones consecutivas,
 * espera N pasadas entre reencolados del mismo id y tras M intentos la abandona (se cuenta y se registra).
 */
public final class RecuperadorInbox implements AutoCloseable {
    /** Seguimiento de un idMensaje pendiente. */
    private static final class Seguimiento { int pasadas,desdeReencolado,reencolados;boolean abandonada; }
    private final RepositorioDatos repositorio;
    private final Encolador cola;
    private final MetricasIngesta metricas;
    private final int maximo,esperaPasadas,maxIntentos,tope;
    private final Map<String,Seguimiento> seguimiento=new HashMap<>(); // solo el hilo del recuperador
    // idMensaje de las criticas abandonadas que siguen pendientes; lo lee otro hilo al apagar, por eso es concurrente
    private final Set<String> abandonados=new ConcurrentSkipListSet<>();
    private final ScheduledExecutorService hilo=Executors.newSingleThreadScheduledExecutor();
    RecuperadorInbox(RepositorioDatos repositorio,Encolador cola,MetricasIngesta metricas,int maximo,int esperaPasadas,int maxIntentos) {
        this(repositorio,cola,metricas,maximo,esperaPasadas,maxIntentos,2000);
    }
    /** tope: maximo de filas pedidas a la bandeja (maximo + abandonadas) para no cargar una lista enorme. */
    RecuperadorInbox(RepositorioDatos repositorio,Encolador cola,MetricasIngesta metricas,int maximo,int esperaPasadas,int maxIntentos,int tope) {
        if(maximo<1 || esperaPasadas<1 || maxIntentos<1 || tope<maximo)
            throw new IllegalArgumentException("Ami.RecuperarMaximo, Ami.RecuperarEsperaPasadas y Ami.RecuperarMaxIntentos deben ser positivos y Ami.RecuperarTopeVentana >= Ami.RecuperarMaximo");
        this.tope=tope;
        this.repositorio=repositorio;this.cola=cola;this.metricas=metricas;this.maximo=maximo;
        this.esperaPasadas=esperaPasadas;this.maxIntentos=maxIntentos;
    }
    void iniciar(int segundos) {
        if(segundos<1) throw new IllegalArgumentException("Ami.RecuperarSeg debe ser positivo");
        hilo.scheduleWithFixedDelay(this::pasada,segundos,segundos,TimeUnit.SECONDS);
    }
    int idsSeguidos() { return seguimiento.size(); }
    /** idMensaje de las criticas abandonadas que siguen sin procesar (ordenados); el servidor los imprime al apagarse. */
    List<String> idsAbandonados() { return new ArrayList<>(abandonados); }
    void pasada() {
        try {
            // Las abandonadas siguen pendientes y ocupan el principio de la lista: se amplia la ventana para ver criticas nuevas.
            int abandonadas=(int)seguimiento.values().stream().filter(x->x.abandonada).count();
            int pedido=(int)Math.min((long)maximo+abandonadas,tope);
            var pendientes=repositorio.pendientesBandeja(pedido);var actuales=new HashSet<String>();
            boolean ventanaLlena=pendientes.length>=pedido;
            if(ventanaLlena && pedido==tope) System.err.println("[inbox] ventana al tope (" + tope + "): pueden quedar criticas sin revisar");
            int revisadas=0;
            for(var s:pendientes) {
                actuales.add(s.idMensaje);
                var previo=seguimiento.get(s.idMensaje);
                if(previo!=null && previo.abandonada) continue; // se salta: ya se contó y registró
                if(++revisadas>maximo) continue; // solo se procesan 'maximo' no abandonadas, pero todas se siguen viendo
                var seg=seguimiento.computeIfAbsent(s.idMensaje,k->new Seguimiento());
                seg.pasadas++;if(seg.reencolados>0) seg.desdeReencolado++;
                if(seg.pasadas<2 || seg.abandonada) continue; // la primera vez solo se observa
                if(seg.reencolados>=maxIntentos) {
                    seg.abandonada=true;abandonados.add(s.idMensaje);metricas.criticasAbandonadas.incrementAndGet();
                    System.err.println("[inbox] critica abandonada tras " + seg.reencolados + " reencolados: " + s.idMensaje);
                    continue;
                }
                if(seg.reencolados>0 && seg.desdeReencolado<esperaPasadas) continue; // quiza sigue en la cola
                String sufijo="-"+s.origenId+"-"+s.seq;
                if(!s.idMensaje.endsWith(sufijo)) { System.err.println("[inbox] idMensaje sin formato de corrida");continue; }
                String corrida=s.idMensaje.substring(0,s.idMensaje.length()-sufijo.length());
                try { cola.critica(corrida,s);metricas.criticasReencoladas.incrementAndGet();seg.reencolados++;seg.desdeReencolado=0; }
                catch(ErrorAmi e) { System.err.println("[inbox] no se pudo reencolar: " + e.razon); }
            }
            // Los ya procesados salen del mapa. Si la ventana estaba llena puede haber pendientes sin ver: no se borra lo no visto.
            if(!ventanaLlena) { seguimiento.keySet().retainAll(actuales);abandonados.retainAll(seguimiento.keySet()); }
        } catch(Exception e) { System.err.println("[inbox] recuperacion fallida: " + e); }
    }
    @Override public void close() {
        hilo.shutdownNow();
        try { hilo.awaitTermination(3,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
