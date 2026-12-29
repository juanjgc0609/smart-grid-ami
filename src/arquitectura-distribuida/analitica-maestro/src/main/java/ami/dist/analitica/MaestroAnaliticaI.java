package ami.dist.analitica;
import SmartGrid.*;
import com.zeroc.Ice.Current;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import ami.comun.ice.ArranqueServicio;

public final class MaestroAnaliticaI implements MaestroAnalitica,AutoCloseable {
    private final Map<String,CorridaAnalitica> corridas=new ConcurrentHashMap<>();
    private final AtomicLong creadas=new AtomicLong(),entregadas=new AtomicLong(),fallidas=new AtomicLong(),reasignadas=new AtomicLong(),duplicados=new AtomicLong();
    CorridaAnalitica crear(String id,List<TareaBalance> tareas,int reintentos) {
        var corrida=new CorridaAnalitica(tareas,reintentos);
        if(corridas.putIfAbsent(id,corrida)!=null) throw new IllegalArgumentException("corrida duplicada");
        creadas.addAndGet(tareas.size());return corrida;
    }
    void retirar(String id) { var c=corridas.remove(id);if(c!=null) c.cerrar(); }
    @Override public TareaBalance[] pedirTareas(String id,String worker,int maximo,Current c) {
        var corrida=corridas.get(id);return corrida==null?new TareaBalance[0]:corrida.pedir(worker,maximo);
    }
    @Override public void entregarResultado(String id,String worker,String tarea,BalanceTransformador[] parciales,long cpu,Current c) {
        var corrida=corridas.get(id);
        if(corrida!=null) {
            synchronized(corrida) {
                int antes=corrida.duplicados();
                if(corrida.entregar(worker,tarea,parciales,cpu)) entregadas.incrementAndGet();
                duplicados.addAndGet(corrida.duplicados()-antes);
            }
        }
    }
    @Override public void reportarFallo(String id,String worker,String tarea,String razon,Current c) {
        var corrida=corridas.get(id);
        if(corrida!=null) {
            synchronized(corrida) {
                int antes=corrida.reencoladas();
                if(corrida.fallar(worker,tarea,razon)) fallidas.incrementAndGet();
                reasignadas.addAndGet(corrida.reencoladas()-antes);
            }
        }
    }
    /** Llamado por el VigilanteTareas. Devuelve cuantas tareas se reasignaron. */
    int revisarVencidas(long ahoraMs,long timeoutMs,int maxReintentos) {
        int total=0;
        for(var corrida:corridas.values()) {
            synchronized(corrida) {
                int n=corrida.revisarVencidas(ahoraMs,timeoutMs,maxReintentos);
                reasignadas.addAndGet(n);total+=n;
            }
        }
        return total;
    }
    long resultadosDuplicados() { return duplicados.get(); }
    long tareasReasignadas() { return reasignadas.get(); }
    void metricas(ArranqueServicio s) {
        s.metrica("tareasCreadas",creadas::get);s.metrica("entregadas",entregadas::get);s.metrica("fallidas",fallidas::get);
        s.metrica("tareasReasignadas",reasignadas::get);s.metrica("resultadosDuplicados",duplicados::get);
    }
    @Override public void close() { corridas.values().forEach(CorridaAnalitica::cerrar);corridas.clear(); }
}
