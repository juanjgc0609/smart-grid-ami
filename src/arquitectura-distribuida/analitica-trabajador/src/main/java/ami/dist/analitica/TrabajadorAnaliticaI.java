package ami.dist.analitica;
import SmartGrid.*;
import ami.comun.analitica.*;
import ami.comun.ice.ArranqueServicio;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.LocalException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.management.ManagementFactory;

/** Dependencias separadas: solo necesita el CSV local y los datos autocontenidos de la tarea. */
public final class TrabajadorAnaliticaI implements TrabajadorAnalitica,AutoCloseable {
    private final String id;
    private final Path telemetria;
    private final int cantidad,timeoutMs,esperaMs,maxFallos,maxVacios;
    private final ExecutorService hilos;
    private final AtomicReference<String> ultimaCorrida=new AtomicReference<>(); // solo la ultima: evita iniciar dos veces la misma y no crece
    private final AtomicLong hechas=new AtomicLong(),fallidas=new AtomicLong(),cpu=new AtomicLong(),memoria=new AtomicLong();
    private volatile boolean cerrado;
    public TrabajadorAnaliticaI(String id,Path telemetria,int cantidad,int timeoutMs) { this(id,telemetria,cantidad,timeoutMs,500,20,0); }
    /** esperaMs: pausa entre reintentos; maxFallos: fallos seguidos de pedirTareas antes de rendirse; maxVacios: lotes vacios seguidos antes de salir (0 = cubrir 150 s). */
    public TrabajadorAnaliticaI(String id,Path telemetria,int cantidad,int timeoutMs,int esperaMs,int maxFallos,int maxVacios) {
        if(cantidad<1 || timeoutMs<1 || esperaMs<1 || maxFallos<1 || maxVacios<0)
            throw new IllegalArgumentException("HilosTrabajador, TimeoutLlamadaMs, EsperaReintentoMs y MaxFallosPedir deben ser positivos");
        this.id=id;this.telemetria=telemetria;this.cantidad=cantidad;this.timeoutMs=timeoutMs;
        this.esperaMs=esperaMs;this.maxFallos=maxFallos;
        // El maestro no distingue "sin tareas ahora" de "corrida terminada" (ambos devuelven lote vacio) y el VigilanteTareas
        // reencola tras TimeoutTareaSeg=300 s: el .cfg fija Ami.MaxVaciosSeguidos=800 (400 s); sin ese valor el defecto cubre solo ~150 s.
        this.maxVacios=maxVacios>0?maxVacios:(int)Math.ceil(150000.0/esperaMs);
        hilos=Executors.newFixedThreadPool(cantidad);
    }
    @Override public void iniciar(String corrida,MaestroAnaliticaPrx maestro,Current actual) {
        if(cerrado || maestro==null || Objects.equals(ultimaCorrida.getAndSet(corrida),corrida)) return;
        for(int i=0;i<cantidad;i++) {
            String trabajador=id+"-h"+i;
            try { hilos.execute(()->consumir(corrida,trabajador,maestro.ice_invocationTimeout(timeoutMs))); }
            catch(RejectedExecutionException e) { if(!cerrado) throw e; }
        }
    }
    private void consumir(String corrida,String worker,MaestroAnaliticaPrx maestro) {
        // Respaldo: el metodo real viene en cada tarea (tarea.metodoEnergia)
        var calculador=new CalculadorBalance(ConfigAnalitica.porDefecto(MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR));
        var recursos=new MedidorRecursos();
        int fallosSeguidos=0,vaciosSeguidos=0;
        while(!cerrado && esActual(corrida)) { // si llego iniciar() de otra corrida, esta queda obsoleta y libera el hilo del pool
            TareaBalance[] tareas;
            try { tareas=maestro.pedirTareas(corrida,worker,1); } // la llamada no se repite sola (Ice.RetryIntervals=-1): reintenta este bucle
            catch(LocalException e) {
                if(++fallosSeguidos>=maxFallos) { System.err.println("[trabajador] maestro no disponible tras " + fallosSeguidos + " intentos, el hilo termina: " + e);return; }
                System.err.println("[trabajador] maestro no disponible, reintento: " + e);
                if(!esperar(corrida)) return;
                continue;
            }
            fallosSeguidos=0;
            if(tareas.length==0) {
                if(++vaciosSeguidos>=maxVacios) return; // corrida terminada o inexistente (no hay otra senal sin cambiar el Slice)
                if(!esperar(corrida)) return; // puede que el vigilante aun reencole la tarea de un trabajador caido
                continue;
            }
            vaciosSeguidos=0;
            for(var tarea:tareas) {
                long inicio=cpuHilo();
                try {
                    if(tarea.metodoEnergia==null || tarea.metodoEnergia.isEmpty()) throw new IllegalArgumentException("tarea sin metodoEnergia");
                    var balances=calculador.procesar(tarea,telemetria);long fin=cpuHilo();
                    long ms=inicio<0 || fin<0?-1:(fin-inicio)/1000000;
                    maestro.entregarResultado(corrida,worker,tarea.idTarea,balances.toArray(BalanceTransformador[]::new),ms);
                    hechas.incrementAndGet();cpu.updateAndGet(v->v<0 || ms<0?-1:v+ms);memoria.accumulateAndGet(recursos.memPicoMb(),Math::max);
                } catch(LocalException e) {
                    // entrega o llamada fallida: el VigilanteTareas del maestro reasigna la tarea; este hilo sigue pidiendo
                    fallidas.incrementAndGet();System.err.println("[trabajador] llamada al maestro fallo, sigo pidiendo: " + e);
                } catch(Exception e) {
                    fallidas.incrementAndGet();
                    try { maestro.reportarFallo(corrida,worker,tarea.idTarea,e.getMessage()==null?e.getClass().getSimpleName():e.getMessage()); }
                    catch(LocalException fallo) { System.err.println("[trabajador] no pudo reportar fallo, el vigilante reasignara la tarea: " + fallo); }
                }
            }
        }
    }
    private boolean esActual(String corrida) { return corrida.equals(ultimaCorrida.get()); }
    private boolean esperar(String corrida) {
        try { Thread.sleep(esperaMs);return !cerrado && esActual(corrida); }
        catch(InterruptedException e) { Thread.currentThread().interrupt();return false; }
    }
    private static long cpuHilo() { var b=ManagementFactory.getThreadMXBean();return b.isCurrentThreadCpuTimeSupported()?b.getCurrentThreadCpuTime():-1; }
    public long tareasHechas() { return hechas.get(); }
    public long tareasFallidas() { return fallidas.get(); }
    void metricas(ArranqueServicio s) { s.metrica("tareasHechas",hechas::get);s.metrica("tareasFallidas",fallidas::get);s.metrica("cpuMs",cpu::get);s.metrica("memPicoMb",memoria::get); }
    @Override public void close() {
        cerrado=true;hilos.shutdown(); // no interrumpir FileChannel mientras calcula una tarea
        try { if(!hilos.awaitTermination(30,TimeUnit.SECONDS)) System.err.println("[trabajador] tarea aun en curso al apagar"); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
