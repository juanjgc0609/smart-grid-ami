package ami.dist.analitica;
import SmartGrid.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Estado de una corrida. El candado solo cubre memoria y espera; nunca contiene llamadas remotas. */
public final class CorridaAnalitica {
    private static final class Asignacion {
        final TareaBalance tarea;
        String trabajador;
        long asignadaMs;
        int fallos,vencimientos;
        final Set<String> propietarios=new HashSet<>(); // quienes la han tenido: un resultado tardio del primero se acepta
        boolean entregada;
        Asignacion(TareaBalance tarea) { this.tarea=tarea; }
    }
    private final Map<String,Asignacion> tareas=new LinkedHashMap<>();
    private final Deque<Asignacion> pendientes=new ArrayDeque<>();
    private final List<BalanceTransformador> balances=new ArrayList<>();
    private final int reintentos;
    private long cpuMs;
    private int terminadas, reencoladas, duplicados;
    private String fallo;
    private boolean cerrada;
    CorridaAnalitica(List<TareaBalance> tareas,int reintentos) {
        if(reintentos<0) throw new IllegalArgumentException("Ami.ReintentosTarea debe ser >= 0");
        this.reintentos=reintentos;
        for(var tarea:tareas) {
            var a=new Asignacion(tarea);if(this.tareas.putIfAbsent(tarea.idTarea,a)!=null) throw new IllegalArgumentException("idTarea duplicado");pendientes.add(a);
        }
    }
    synchronized TareaBalance[] pedir(String worker,int maximo) {
        if(cerrada || fallo!=null || worker==null || worker.isBlank() || maximo<=0) return new TareaBalance[0];
        var lote=new ArrayList<TareaBalance>();
        while(!pendientes.isEmpty() && lote.size()<Math.min(maximo,8)) {
            var a=pendientes.removeFirst();a.trabajador=worker;a.propietarios.add(worker);a.asignadaMs=System.currentTimeMillis();lote.add(a.tarea);
        }
        return lote.toArray(TareaBalance[]::new);
    }
    synchronized boolean entregar(String worker,String id,BalanceTransformador[] parciales,long cpu) {
        var a=tareas.get(id);
        if(cerrada || fallo!=null || a==null) return false;
        if(a.entregada) { duplicados++;return false; } // ya llego el primero: este se descarta y no se suma al balance
        if(worker==null || !a.propietarios.contains(worker)) return false;
        if(parciales==null || parciales.length==0) { fallo="tarea " + id + " entrego un resultado vacio";notifyAll();return false; }
        var meses=new HashSet<Integer>();
        for(var b:parciales) {
            if(b==null || !a.tarea.transformerId.equals(b.transformerId) || !a.tarea.circuitId.equals(b.circuitId)
                || b.mes<a.tarea.mesDesde || b.mes>a.tarea.mesHasta || !meses.add(b.mes)) {
                fallo="resultado invalido para tarea " + id;notifyAll();return false;
            }
        }
        balances.addAll(Arrays.asList(parciales));a.entregada=true;terminadas++;pendientes.remove(a); // pudo estar reencolada por vencimiento
        cpuMs=cpu<0 || cpuMs<0 ? -1 : cpuMs+cpu;notifyAll();return true;
    }
    synchronized boolean fallar(String worker,String id,String razon) {
        var a=tareas.get(id);
        if(cerrada || fallo!=null || a==null || a.entregada || (a.trabajador==null || !Objects.equals(a.trabajador,worker))) return false;
        a.trabajador=null;
        if(a.fallos++<reintentos) { pendientes.addLast(a);reencoladas++; }
        else fallo="tarea " + id + " fallo: " + razon;
        notifyAll();return true;
    }
    /** Vigilante: devuelve a pendientes las tareas asignadas hace mas de timeoutMs; tras maxReintentos la corrida falla. Reloj inyectado. */
    synchronized int revisarVencidas(long ahoraMs,long timeoutMs,int maxReintentos) {
        if(cerrada || fallo!=null) return 0;
        int n=0;
        for(var a:tareas.values()) {
            if(a.entregada || a.trabajador==null || ahoraMs-a.asignadaMs<=timeoutMs) continue;
            a.trabajador=null;
            if(a.vencimientos++<maxReintentos) { pendientes.addLast(a);reencoladas++;n++; }
            else { fallo="tarea " + a.tarea.idTarea + " sin resultado tras " + maxReintentos + " reasignaciones por vencimiento";break; }
        }
        if(n>0 || fallo!=null) notifyAll();
        return n;
    }
    synchronized List<BalanceTransformador> esperar(int timeoutSeg) throws ErrorAmi {
        long fin=System.nanoTime()+TimeUnit.SECONDS.toNanos(timeoutSeg);
        while(fallo==null && terminadas<tareas.size() && !cerrada) {
            long falta=fin-System.nanoTime();
            if(falta<=0) { cerrada=true;throw new ErrorAmi("plazo agotado; tareas sin terminar: " + (tareas.size()-terminadas)); }
            try { TimeUnit.NANOSECONDS.timedWait(this,falta); }
            catch(InterruptedException e) { Thread.currentThread().interrupt();cerrada=true;throw new ErrorAmi("corrida interrumpida"); }
        }
        if(fallo!=null) throw new ErrorAmi(fallo);
        if(cerrada) throw new ErrorAmi("corrida cerrada");
        return new ArrayList<>(balances);
    }
    synchronized void cerrar() { cerrada=true;notifyAll(); }
    synchronized int reencoladas() { return reencoladas; }
    synchronized int duplicados() { return duplicados; }
    synchronized long cpuMs() { return cpuMs; }
}
