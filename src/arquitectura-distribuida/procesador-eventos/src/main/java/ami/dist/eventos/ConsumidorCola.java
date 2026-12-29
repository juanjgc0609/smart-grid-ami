package ami.dist.eventos;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import ami.comun.persistencia.RepositorioDatos;
import ami.comun.eventos.*;
import java.util.*;
import java.util.concurrent.*;

/** Pull sin reintento: un tomar confirmado por el servidor ya retiro los mensajes de la cola. */
public final class ConsumidorCola implements AutoCloseable {
    private final Localizador<ColaDatagramasPrx> cola;
    private final RepositorioDatos repositorio;
    private final CategorizadorEventos categorizador;
    private final PriorizadorEventos priorizador;
    private final ReglasEstado reglas;
    private final PublicadorCambios publicador;
    private final MetricasProcesador metricas;
    private final Object ordenEstado=new Object();
    private final ExecutorService hilos;
    private final int cantidad,maximo,esperaMs;
    private volatile boolean cerrado;
    ConsumidorCola(Localizador<ColaDatagramasPrx> cola,RepositorioDatos repositorio,CodigosEvento codigos,
            ReglasEstado reglas,PublicadorCambios publicador,MetricasProcesador metricas,int cantidad,int maximo,int esperaMs,int timeoutMs) {
        if(cantidad<1 || maximo<1 || esperaMs<0 || esperaMs>500 || (timeoutMs>0 && esperaMs>timeoutMs/4))
            throw new IllegalArgumentException("Consumidores/TomarMaximo positivos; TomarEsperaMs <= 500 y <= TimeoutLlamadaMs/4");
        this.cola=cola;this.repositorio=repositorio;this.reglas=reglas;this.publicador=publicador;this.metricas=metricas;
        this.cantidad=cantidad;this.maximo=maximo;this.esperaMs=esperaMs;
        categorizador=new CategorizadorEventos(codigos);priorizador=new PriorizadorEventos(codigos);hilos=Executors.newFixedThreadPool(cantidad);
    }
    void iniciar() { for(int i=0;i<cantidad;i++) hilos.execute(this::consumir); }
    private void consumir() {
        while(!cerrado) {
            try { procesar(cola.invocarSinReintento(p->p.tomar(maximo,esperaMs))); }
            catch(ErrorAmi | com.zeroc.Ice.LocalException e) {
                if(cerrado) return;
                System.err.println("[consumidor] cola no disponible: " + e);
                try { Thread.sleep(200); } catch(InterruptedException interrumpido) { Thread.currentThread().interrupt();return; }
            } catch(RuntimeException e) {
                // Un error inesperado no debe matar el hilo del pool: se registra y se sigue consumiendo.
                if(cerrado) return;
                metricas.erroresInesperados.incrementAndGet();
                System.err.println("[consumidor] " + Thread.currentThread().getName() + " error inesperado: " + e);
            }
        }
    }
    void procesar(MensajeCola[] mensajes) {
        metricas.mensajesTomados.addAndGet(mensajes.length);
        Map<String,List<Lectura>> normales=new LinkedHashMap<>();
        for(var m:mensajes) {
            if(m.idMensaje==null || m.idMensaje.isEmpty()) normales.computeIfAbsent(m.idCorrida,k->new ArrayList<>()).addAll(Arrays.asList(m.lecturas));
            else {
                try { critica(m); }
                catch(IllegalArgumentException e) { invalido(e); }
                catch(ErrorAmi | RuntimeException e) { fallo(m.lecturas.length,e); }
            }
        }
        for(var par:normales.entrySet()) {
            try { normales(par.getKey(),par.getValue()); }
            catch(IllegalArgumentException e) { invalido(e); }
            catch(ErrorAmi | RuntimeException e) { fallo(par.getValue().size(),e); }
        }
    }
    private void normales(String corrida,List<Lectura> lecturas) throws ErrorAmi {
        var eventos=categorizador.categorizarLote(lecturas.toArray(Lectura[]::new));
        eventos.replaceAll(priorizador::asignar);eventos.sort(Comparator.comparingInt(e->e.prioridad));
        repositorio.guardarLecturas(corrida,lecturas.toArray(Lectura[]::new));metricas.lecturasPersistidas.addAndGet(lecturas.size());
        if(!eventos.isEmpty()) { repositorio.guardarEventos(corrida,eventos.toArray(EventoRed[]::new));metricas.eventos.addAndGet(eventos.size()); }
        aplicar(eventos,lecturas);
    }
    private void critica(MensajeCola m) throws ErrorAmi {
        if(m.lecturas.length!=1) throw new ErrorAmi("critica debe contener una lectura");
        var l=m.lecturas[0];var evento=categorizador.categorizar(l,m.idMensaje).orElseThrow(()->new IllegalArgumentException("critica sin evento"));
        evento=priorizador.asignar(evento);
        // RepositorioRemoto usa SIN reintento: si se pierde el ACK de commit no se interpreta un 0 repetido.
        int insertados=repositorio.guardarEventosCriticos(m.idCorrida,new EventoRed[]{evento},new String[]{m.idMensaje});
        if(insertados==0) { metricas.criticasDuplicadasDescartadas.incrementAndGet();return; }
        metricas.eventosCriticosInsertados.addAndGet(insertados);
        // El evento y la bandeja ya estan confirmados: se aplica la regla de estado (y la notificacion) YA.
        // Ventana restante: si guardarLecturas falla, la lectura de esta critica puede perderse; el evento y el estado no.
        aplicar(List.of(evento),List.of(l));
        try { repositorio.guardarLecturas(m.idCorrida,m.lecturas);metricas.lecturasPersistidas.incrementAndGet(); }
        catch(ErrorAmi | RuntimeException e) {
            metricas.lecturasNoGuardadas.incrementAndGet();
            System.err.println("[consumidor] critica " + m.idMensaje + ": lectura no guardada: " + e);
        }
    }
    /** Error permanente (mensaje que nunca sera valido): reintentar no sirve; se cuenta y se sigue. */
    private void invalido(IllegalArgumentException e) {
        metricas.mensajesInvalidos.incrementAndGet();
        System.err.println("[consumidor] mensaje invalido descartado: " + e.getMessage());
    }
    private void aplicar(List<EventoRed> eventos,List<Lectura> lecturas) {
        synchronized(ordenEstado) {
            var cambios=reglas.aplicar(eventos,lecturas);publicador.agregar(cambios.toArray(EstadoTransformador[]::new));
        }
    }
    private void fallo(int lecturas,Exception e) {
        metricas.lotesFallidos.incrementAndGet();metricas.lecturasEnLotesFallidos.addAndGet(lecturas);
        System.err.println("[consumidor] lote fallido: " + e);
    }
    @Override public void close() {
        cerrado=true;hilos.shutdownNow();
        try { hilos.awaitTermination(3,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
