package ami.simulador;

import SmartGrid.IngestaPrx;
import SmartGrid.RegistroServiciosPrx;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.canal.CanalConFallos;
import ami.simulador.canal.CanalDirecto;
import ami.simulador.canal.CanalDistribuido;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.campo.ControlCampo;
import ami.simulador.campo.ReportesCampo;
import ami.simulador.campo.TerminalCampo;
import ami.simulador.confiable.BandejaSalida;
import ami.simulador.confiable.EmisorConfiable;
import ami.simulador.fuente.FabricaFuentes;
import ami.simulador.fuente.FuenteDispositivo;
import ami.simulador.inyeccion.InyectorEventos;
import ami.simulador.inyeccion.RegistroInyecciones;
import ami.simulador.metricas.RegistroEnvios;
import com.zeroc.Ice.Communicator;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Orquestador del simulador: arma las fuentes (replay o sinteticas), el canal de envio (directo al monolito o
 * distribuido, con fallos opcionales) y un ScheduledExecutorService con un EmisorTransformador por transformador.
 * Ciclo de vida: crear() -> ejecutar() (bloquea hasta terminar) -> terminar() (idempotente; tambien lo llama el
 * shutdown hook de SimuladorMain). El Communicator de Ice lo crea y lo destruye quien llama.
 */
public final class Simulador {
    private static final int SEGUNDOS_ENTRE_AVISOS = 5;

    private final ConfigSimulador cfg;
    private final CodigosEvento codigos;
    private final CanalEnvio canal;
    private final Map<String, List<FuenteDispositivo>> fuentesPorTransformador;
    private final List<InyectorEventos.Programado> programados;
    private final RegistroEnvios registro = new RegistroEnvios();
    private final RegistroInyecciones inyecciones = new RegistroInyecciones();
    private final ScheduledThreadPoolExecutor pool;
    private volatile boolean detenido;
    private volatile EmisorConfiable confiable;      // null salvo destino distribuida
    private boolean terminado;
    private long inicioNs;
    private double limiteSeg = Double.POSITIVE_INFINITY;
    private final int hilos;
    private final java.util.Set<String> macros;
    private final Map<String, String> terminalesCampo;   // transformador -> id de su Terminal Portatil (TP-<transformador>)
    private final Map<String, InyectorEventos> inyectoresCampo = new java.util.concurrent.ConcurrentHashMap<>();

    private Simulador(ConfigSimulador cfg, CodigosEvento codigos, CanalEnvio canal,
                      Map<String, List<FuenteDispositivo>> fuentes, List<InyectorEventos.Programado> programados,
                      Map<String, String> terminalesCampo) {
        this.terminalesCampo = terminalesCampo;
        this.cfg = cfg;
        this.codigos = codigos;
        this.canal = canal;
        this.fuentesPorTransformador = fuentes;
        this.programados = programados;
        this.hilos = cfg.hilos == 0 ? Math.max(1, fuentes.size()) : cfg.hilos;
        this.macros = new java.util.HashSet<>();
        for (List<FuenteDispositivo> lista : fuentes.values()) if (!lista.isEmpty())
            macros.add(lista.get(lista.size()-1).dispositivoId());
        if (hilos < fuentes.size()) System.err.println("[simulador] AVISO: Hilos menor que transformadores; las llamadas sincronas pueden limitar la carga");
        AtomicInteger n = new AtomicInteger();
        ThreadFactory fabrica = r -> new Thread(r, "emisor-" + n.incrementAndGet());
        this.pool = new ScheduledThreadPoolExecutor(hilos, fabrica);
        this.pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);   // al apagar, los ticks pendientes se descartan
        // Esos emisores no ejecutan alTerminar; el latch no representa emisores cerrados al apagar.
        // terminar() cierra igualmente todas las fuentes despues de esperar al pool.
    }

    /** Lee la topologia, arma fuentes y canal segun la configuracion. */
    public static Simulador crear(ConfigSimulador cfg, Communicator com, CodigosEvento codigos) throws Exception {
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(cfg.datasetCarpeta));
        List<String> transformadores = cfg.seleccionar(mapa);

        Map<String, List<FuenteDispositivo>> fuentes = new LinkedHashMap<>();
        IndiceTelemetria indice = null;
        Path csv = cfg.datasetCarpeta.resolve(ArchivosDataset.TELEMETRIA);
        if (cfg.modo == ConfigSimulador.Modo.REPLAY) {
            indice = IndiceTelemetria.cargar(cfg.indiceCarpeta, csv);      // exige indice completo y del mismo CSV
        }
        CanalEnvio canal = null;
        try {
            for (String t : transformadores) {
                fuentes.put(t, cfg.modo == ConfigSimulador.Modo.REPLAY
                        ? FabricaFuentes.replay(mapa, t, indice, csv, cfg.desdeMs, cfg.hastaMs)
                        : FabricaFuentes.sintetica(mapa, t, cfg.desdeMs, cfg.hastaMs, cfg.semilla));
            }

            for (List<FuenteDispositivo> lista : fuentes.values()) for (FuenteDispositivo f : lista)
                if (f instanceof ami.simulador.fuente.FuenteReplay replay) replay.posicionar();
            canal = crearCanal(cfg, com);
            List<InyectorEventos.Programado> programados = cfg.eventosProgramados == null
                    ? List.of() : InyectorEventos.leerProgramados(cfg.eventosProgramados);
            java.util.Set<String> medidores = new java.util.HashSet<>();
            for (String t : transformadores) medidores.addAll(mapa.medidoresDe(t));
            if (cfg.terminalesCampo > transformadores.size())
                throw new IllegalArgumentException("Simulador.TerminalesCampo=" + cfg.terminalesCampo
                        + " supera los transformadores seleccionados (" + transformadores.size() + ")");
            // Terminales Portatiles de Campo: uno por transformador, en los N primeros de la seleccion
            Map<String, String> terminales = new LinkedHashMap<>();
            for (int i = 0; i < cfg.terminalesCampo; i++) terminales.put(transformadores.get(i), "TP-" + transformadores.get(i));
            for (InyectorEventos.Programado p : programados) {
                if (!medidores.contains(p.meterId)) throw new IllegalArgumentException("EventosProgramados: medidor inexistente o fuera de seleccion: " + p.meterId);
                if (!InyectorEventos.inyectable(codigos, p.codigo)) throw new IllegalArgumentException("EventosProgramados: codigo desconocido o NORMAL: " + p.codigo);
            }
            double limite = cfg.duracionSeg > 0 ? Math.min(cfg.duracionSeg, cfg.perfil.duracionTotalSeg()) : cfg.perfil.duracionTotalSeg();
            double requeridos = cfg.perfil.ticksEsperados(limite);
            if (Double.isFinite(limite) && (cfg.hastaMs-cfg.desdeMs)/30000.0 < requeridos)
                System.err.println("[simulador] AVISO: ventana Desde-Hasta insuficiente para " + requeridos + " ticks nominales por dispositivo");
            return new Simulador(cfg, codigos, canal, fuentes, programados, terminales);
        } catch (Exception | Error e) {
            for (List<FuenteDispositivo> lista : fuentes.values()) for (FuenteDispositivo f : lista) f.close();
            if (canal != null) canal.cerrar();
            throw e;
        }
    }

    private static CanalEnvio crearCanal(ConfigSimulador cfg, Communicator com) throws Exception {
        CanalEnvio base;
        if (cfg.destino == ConfigSimulador.Destino.MONOLITO) {
            base = new CanalDirecto(IngestaPrx.uncheckedCast(com.stringToProxy(cfg.ingestaProxy)), cfg.idCorrida);
        } else {
            base = new CanalDistribuido(RegistroServiciosPrx.uncheckedCast(com.stringToProxy(cfg.registroProxy)),
                    cfg.idCorrida, cfg.relocalizarSeg);
        }
        return base;
    }

    public RegistroEnvios registro() {
        return registro;
    }

    public RegistroInyecciones inyecciones() {
        return inyecciones;
    }

    /**
     * Arranca todos los emisores y espera a que terminen (se agotan las lecturas), se cumpla la duracion
     * (Simulador.DuracionSeg o el total del PerfilCarga) o alguien llame terminar().
     */
    public void ejecutar() throws InterruptedException {
        if (detenido) return;
        inicioNs = System.nanoTime();
        limiteSeg = cfg.duracionSeg > 0 ? Math.min(cfg.duracionSeg, cfg.perfil.duracionTotalSeg())
                : cfg.perfil.duracionTotalSeg();
        CanalEnvio enlace = new CanalConFallos(canal, cfg.corteInicioSeg, cfg.corteSeg, cfg.perdida,
                cfg.perderAck, cfg.semilla, () -> (System.nanoTime()-inicioNs)/1e9);
        registro.iniciar(inicioNs);
        // Reliable Messaging (solo destino distribuida): el EmisorConfiable envuelve al enlace con fallos, asi cada
        // reintento cruza de nuevo el CanalConFallos. Contra el monolito no hay ruta confiable.
        if (cfg.destino == ConfigSimulador.Destino.DISTRIBUIDA) {
            try {
                confiable = new EmisorConfiable(enlace, new BandejaSalida(cfg.outbox, cfg.idCorrida), registro,
                        cfg.idCorrida, cfg.reintentoMs, cfg.loteConfiable);
            } catch (IOException e) {
                throw new IllegalStateException("No se pudo abrir el outbox " + cfg.outbox.resolve(cfg.idCorrida)
                        + " (Simulador.Outbox): " + e, e);
            }
        }
        int indiceEmisor = 0;
        CountDownLatch pendientes = new CountDownLatch(fuentesPorTransformador.size());
        List<EmisorTransformador> emisores = new ArrayList<>();
        Map<String, EmisorTransformador> relojesCampo = new java.util.HashMap<>();   // reloj simulado de cada transformador (R1.3)
        Map<String, String> macrosCampo = new LinkedHashMap<>();
        for (Map.Entry<String, List<FuenteDispositivo>> e : fuentesPorTransformador.entrySet()) {
            // un inyector por emisor, con semilla propia: reproducible sin depender del orden de los hilos
            InyectorEventos inyector = new InyectorEventos(cfg.probCritico, cfg.codigosCriticos,
                    cfg.semilla * 31 + e.getKey().hashCode(), programados, inyecciones);
            String tp = terminalesCampo.get(e.getKey());
            java.util.Set<String> excluidos = new java.util.HashSet<>(macros);   // macros y TP no entran al sorteo aleatorio
            if (tp != null) excluidos.add(tp);
            inyector.excluir(excluidos);
            for (FuenteDispositivo fuente : e.getValue()) inyectoresCampo.put(fuente.dispositivoId(), inyector);
            if (tp != null) inyectoresCampo.put(tp, inyector);
            if (!e.getValue().isEmpty())
                macrosCampo.put(e.getKey(), e.getValue().get(e.getValue().size() - 1).dispositivoId());
            EmisorTransformador emisor = new EmisorTransformador(e.getKey(), e.getValue(), inyector, enlace, registro, codigos,
                    cfg.loteTamano, cfg.perfil, pool, inicioNs, () -> detenido || (System.nanoTime()-inicioNs)/1e9 >= limiteSeg, pendientes::countDown, confiable);
            if (tp != null) emisor.terminalCampo(tp, cfg.terminalCadenciaTicks);
            emisores.add(emisor);
            relojesCampo.put(e.getKey(), emisor);
            emisor.desfase(cfg.desfase
                    ? (long) (cfg.perfil.periodoNs(0) * ((double) indiceEmisor / fuentesPorTransformador.size())) : 0);
            indiceEmisor++;
        }
        System.out.printf("[simulador] corrida %s: %d transformadores, modo=%s destino=%s hilos=%d%n", cfg.idCorrida,
                emisores.size(), cfg.modo.name().toLowerCase(), cfg.destino.name().toLowerCase(), hilos);
        for (EmisorTransformador em : emisores) {
            em.arrancar();
        }
        if (cfg.terminal && !detenido) {
            ControlCampo control = new ControlCampo(inyectoresCampo, macrosCampo, new java.util.HashSet<>(terminalesCampo.values()), codigos, () -> detenido,
                    () -> "corrida=" + cfg.idCorrida + " t=" + registro.segundoActual()
                            + "s lotes=" + registro.lotes() + " enviados=" + registro.enviados()
                            + " aceptados=" + registro.aceptados() + " perdidos=" + registro.perdidos()
                            + " inyectados=" + inyecciones.cantidad()
                            + " criticas_confirmadas=" + registro.criticasConfirmadas()
                            + " confiables_pendientes=" + (confiable == null ? 0 : confiable.pendientes()),
                    () -> detenido = true, new ReportesCampo(cfg.idCorrida, enlace, transformador -> {
                        EmisorTransformador em = relojesCampo.get(transformador);
                        long ts = em == null ? Long.MIN_VALUE : em.tsSimulado();
                        return ts == Long.MIN_VALUE ? cfg.desdeMs : ts;
                    }));
            Thread terminal = new Thread(new TerminalCampo(new java.io.InputStreamReader(System.in,
                    java.nio.charset.StandardCharsets.UTF_8), System.out, () -> detenido, control::ejecutar), "terminal-campo");
            // readLine de System.in no es interrumpible: no debe impedir que el proceso termine.
            terminal.setDaemon(true);
            terminal.start();
        }

        int avisos = 0;
        try {
            while (!pendientes.await(100, TimeUnit.MILLISECONDS)) {
                double transcurrido = (System.nanoTime() - inicioNs) / 1e9;
                if (transcurrido >= limiteSeg || detenido) {
                    break;
                }
                if (++avisos % (SEGUNDOS_ENTRE_AVISOS * 10) == 0) {
                    System.out.printf("[simulador] t=%.0fs lotes=%d enviados=%d aceptados=%d perdidos=%d%n", transcurrido,
                            registro.lotes(), registro.enviados(), registro.aceptados(), registro.perdidos());
                }
            }
        } finally { detenido = true; registro.detenerReloj(); }
    }

    private void registrarPlanNominal() {
        double duracion = registro.duracionSeg();
        // Cada TP equivale a 1/cadencia dispositivos (emite una lectura cada "cadencia" ticks)
        double dispositivos = fuentesPorTransformador.values().stream().mapToLong(List::size).sum()
                + (double) terminalesCampo.size() / cfg.terminalCadenciaTicks;
        registro.nominal(duracion <= 0 ? 0 : cfg.perfil.ticksEsperados(duracion) * dispositivos / duracion);
        // Integral nominal por dispositivo, sin fase por transformador; admite fracciones de tick.
        for (long segundo = 0; segundo < Math.ceil(duracion); segundo++) {
            registro.ticksPlanificados(segundo, planNominal(cfg.perfil, segundo, duracion, dispositivos));
        }
    }

    static double planNominal(PerfilCarga perfil, long segundo, double duracion, double dispositivos) {
        return dispositivos * (perfil.ticksEsperados(Math.min(segundo + 1.0, duracion))
                - perfil.ticksEsperados((double) segundo));
    }

    /**
     * Apagado limpio e idempotente: deja de programar ticks, espera los envios en curso, cierra fuentes y canal y
     * vuelca las metricas (envios_*.csv, resumen_*.csv e inyecciones_*.csv) en Resultados.Carpeta.
     */
    public synchronized void terminar() {
        if (terminado) {
            return;
        }
        terminado = true;
        detenido = true;
        registro.detenerReloj();
        pool.shutdown();                                          // no acepta ticks nuevos; los pendientes se descartan
        try {
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {   // espera los envios que estan en curso
                System.err.println("[simulador] hay envios que no terminaron en 10 s: se interrumpen");
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        for (List<FuenteDispositivo> lista : fuentesPorTransformador.values()) {
            for (FuenteDispositivo f : lista) {
                InyectorEventos inyector = inyectoresCampo.get(f.dispositivoId());
                if (inyector != null) inyector.agotar(f.dispositivoId());
                f.close();
            }
        }
        for (String tp : terminalesCampo.values()) {
            InyectorEventos inyector = inyectoresCampo.get(tp);
            if (inyector != null) inyector.agotar(tp);
        }
        // Ya no hay emisores: se vacia lo pendiente (tiempo acotado) ANTES de cerrar el canal y de escribir el resumen.
        if (confiable != null) confiable.cerrar(cfg.cierreConfiableMs);
        canal.cerrar();
        registrarPlanNominal();
        inyecciones.terminar();
        registro.fijarCriticosInyectados(inyecciones.cantidadCriticas(codigos));   // las alertas no cuentan como criticas
        registro.terminar();
        System.out.println("[simulador] resumen de la corrida " + cfg.idCorrida + ":");
        System.out.println(registro.texto());
        try {
            List<Path> archivos = new ArrayList<>(registro.escribir(cfg.resultadosCarpeta, cfg.idCorrida,
                    cfg.destino.name().toLowerCase(), cfg.modo.name().toLowerCase()));
            archivos.add(inyecciones.escribir(cfg.resultadosCarpeta, cfg.idCorrida));
            System.out.println("[simulador] metricas en " + archivos);
        } catch (IOException e) {
            System.err.println("[simulador] no se pudieron escribir las metricas: " + e);
        }
    }
}
