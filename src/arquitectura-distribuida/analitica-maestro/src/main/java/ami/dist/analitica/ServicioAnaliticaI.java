package ami.dist.analitica;
import SmartGrid.*;
import ami.comun.ice.*;
import ami.comun.persistencia.RepositorioDatos;
import ami.comun.analitica.*;
import ami.comun.csv.*;
import ami.comun.dataset.*;
import ami.comun.dominio.MapaTopologia;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.LocalException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.lang.management.ManagementFactory;

/** Sujeto interno: el Proxy de acceso ya comprobo el rol. Sin llamadas remotas dentro de candados. */
public final class ServicioAnaliticaI implements ServicioAnalitica {
    private final MaestroAnaliticaI maestro;
    private final MaestroAnaliticaPrx callback;
    private final Localizador<TrabajadorAnaliticaPrx> trabajadores;
    private final RepositorioDatos repositorio;
    private final Path dataset,indice;
    private final ConfigAnalitica config;
    private final int mesesPorTarea,timeoutSeg,reintentos;
    private final double toleranciaKwh; // Ami.ToleranciaKwh: diferencia maxima de energia para que una fila cuadre con la referencia
    private final AtomicLong secuencia=new AtomicLong(),duracion=new AtomicLong(),cpu=new AtomicLong(),memoria=new AtomicLong(),omitidos=new AtomicLong();
    public ServicioAnaliticaI(MaestroAnaliticaI maestro,MaestroAnaliticaPrx callback,Localizador<TrabajadorAnaliticaPrx> trabajadores,
        RepositorioDatos repositorio,Path dataset,Path indice,ConfigAnalitica config,int mesesPorTarea,int timeoutSeg,int reintentos,double toleranciaKwh) {
        if(!(toleranciaKwh>=0) || Double.isInfinite(toleranciaKwh)) throw new IllegalArgumentException("Ami.ToleranciaKwh debe ser un numero finito >= 0, no "+toleranciaKwh);
        if(mesesPorTarea<1 || timeoutSeg<1 || reintentos<0) throw new IllegalArgumentException("MesesPorTarea/TimeoutAnaliticaSeg positivos y ReintentosTarea >= 0");
        this.maestro=maestro;this.callback=callback;this.trabajadores=trabajadores;this.repositorio=repositorio;
        this.dataset=dataset;this.indice=indice;this.config=config;this.mesesPorTarea=mesesPorTarea;this.timeoutSeg=timeoutSeg;this.reintentos=reintentos;this.toleranciaKwh=toleranciaKwh;
    }
    @Override public ResultadoAnalitica ejecutarBalanceAnual(Credencial c,ParametrosAnalitica p,Current actual) throws ErrorAmi {
        if(p==null || p.trabajadores<0) throw new ErrorAmi("parametros de analitica invalidos");
        String id="distribuida-"+System.currentTimeMillis()+"-"+secuencia.incrementAndGet();
        long inicioMs=System.currentTimeMillis(),inicioNs=System.nanoTime(),cpuInicio=cpuHilo();
        var recursos=new MedidorRecursos();
        try {
            var mapa=new MapaTopologia(repositorio.obtenerTopologia());
            Path telemetria=dataset.resolve(ArchivosDataset.TELEMETRIA);
            var idx=IndiceTelemetria.cargar(indice,telemetria);
            var tareas=FabricaTareas.crearPorBloques(mapa,idx,config,p.mesDesde,p.mesHasta,p.transformadores==null?null:Arrays.asList(p.transformadores),mesesPorTarea);
            var disponibles=trabajadores.todos();int cantidad=p.trabajadores==0?disponibles.size():p.trabajadores;
            if(cantidad<1 || cantidad>disponibles.size()) throw new ErrorAmi("trabajadores disponibles insuficientes");
            var corrida=maestro.crear(id,tareas,reintentos);
            cantidad=iniciarTrabajadores(id,disponibles,cantidad);
            var balances=corrida.esperar(timeoutSeg);
            Path cuadrillas=dataset.resolve(ArchivosDataset.CUADRILLAS);
            var reportes=Files.exists(cuadrillas)?LectorCuadrillasCsv.leer(cuadrillas):null;
            long ms=(System.nanoTime()-inicioNs)/1000000;
            var resultado=ArmadorResultado.armar(id,"distribuida",cantidad,ms,balances,reportes,mapa,config);
            long cpuFin=cpuHilo(),cpuMaestro=(cpuInicio<0 || cpuFin<0)?-1:(cpuFin-cpuInicio)/1000000;
            resultado.cpuMsTotal=cpuMaestro<0 || corrida.cpuMs()<0?-1:cpuMaestro+corrida.cpuMs();
            resultado.memPicoMb=recursos.memPicoMb(); // memoria del maestro; cada trabajador tiene su propio CSV
            resultado.cargaMaquina=MedidorRecursos.cargaMaquina();resultado.tareasReasignadas=corrida.reencoladas();
            resultado.parametros="meses "+p.mesDesde+"-"+p.mesHasta+", metodoEnergia "+config.metodoEnergia+", mesesPorTarea "+mesesPorTarea+", toleranciaKwh "+toleranciaKwh;
            // La validacion va despues de medir la duracion (ms): no cuenta en duracionMs, igual que en el monolito. -1 = sin referencia.
            // Si la referencia esta mal formada no se pierde la analitica ya calculada: filasSinCuadrar = -1 y el motivo en stderr.
            try {
                resultado.filasSinCuadrar=ValidadorReferencia.contarSinCuadrar(dataset.resolve(ArchivosDataset.REFERENCIA),balances,
                    p.mesDesde,p.mesHasta,p.transformadores==null?null:Arrays.asList(p.transformadores),toleranciaKwh);
            } catch(java.io.IOException | RuntimeException e) {
                resultado.filasSinCuadrar=-1;
                System.err.println("[maestro] no se pudo validar contra la referencia: " + e);
            }
            duracion.set(ms);cpu.set(resultado.cpuMsTotal);memoria.set(resultado.memPicoMb);
            try { repositorio.guardarResultado(resultado,inicioMs); }
            catch(ErrorAmi e) { System.err.println("[maestro] no se pudo guardar resultado " + id + ": " + e.razon); }
            return resultado;
        } catch(ErrorAmi e) {
            System.err.println("[maestro] corrida " + id + " fallo: " + e.razon);throw e;
        } catch(java.io.IOException | IllegalArgumentException | IllegalStateException | LocalException e) {
            System.err.println("[maestro] corrida " + id + " fallo: " + e);
            throw new ErrorAmi("la analitica fallo: " + e.getMessage());
        } finally { maestro.retirar(id); }
    }
    /** Master-Worker: avisa a cada trabajador por separado; uno caido se omite (los demas tiran tareas con pedirTareas).
     *  Devuelve cuantos arrancaron, hasta "cantidad"; falla solo si ninguno arranco. iniciar no es idempotente: una llamada por proxy.
     *  Limite: si un iniciar expira por timeout, el trabajador pudo haber arrancado igual; entonces "iniciados"
     *  queda subestimado y los trabajadores omitidos, sobrecontados. */
    private int iniciarTrabajadores(String id,List<TrabajadorAnaliticaPrx> disponibles,int cantidad) throws ErrorAmi {
        int iniciados=0;
        for(var worker:disponibles) {
            if(iniciados>=cantidad) break;
            try { worker.iniciar(id,callback);iniciados++; }
            catch(LocalException e) {
                omitidos.incrementAndGet();
                System.err.println("[maestro] trabajador " + worker.ice_getIdentity().name + " no disponible, se omite: " + e);
            }
        }
        if(iniciados==0) throw new ErrorAmi("ningun trabajador de analitica pudo iniciarse (" + disponibles.size() + " registrados)");
        if(iniciados<cantidad) System.err.println("[maestro] corrida " + id + ": se pidieron " + cantidad + " trabajadores y solo iniciaron " + iniciados);
        return iniciados;
    }
    long trabajadoresOmitidos() { return omitidos.get(); }
    @Override public BalanceTransformador[] consultarBalance(Credencial c,String corrida,int mes,Current actual) throws ErrorAmi {
        return repositorio.consultarBalance(corrida,mes);
    }
    static long cpuHilo() {
        var bean=ManagementFactory.getThreadMXBean();return bean.isCurrentThreadCpuTimeSupported()?bean.getCurrentThreadCpuTime():-1;
    }
    void metricas(ArranqueServicio s) { s.metrica("duracionMs",duracion::get);s.metrica("cpuMsTotal",cpu::get);s.metrica("memPicoMb",memoria::get);s.metrica("trabajadoresOmitidos",omitidos::get); }
}
