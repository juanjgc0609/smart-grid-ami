package ami.simulador;

import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.confiable.EmisorConfiable;
import ami.simulador.fuente.FuenteDispositivo;
import ami.simulador.inyeccion.InyectorEventos;
import ami.simulador.metricas.RegistroEnvios;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Emisor de UN transformador: simula sus 8 medidores y su macromedidor (9 fuentes). En cada tick toma la siguiente
 * lectura de cada fuente (30 s de tiempo simulado), les pone la marca de emision, deja que el inyector marque
 * eventos (criticos o alertas) y las envia: primero las criticas (al EmisorConfiable si el destino lo tiene; si no, por
 * canal.enviarCriticos sin reintentos), luego las normales por el canal en lotes de a lo sumo "loteTamano" lecturas.
 *
 * Que pasa si el envio tarda mas que el periodo: el emisor tiene UNA sola tarea pendiente en el scheduler (se vuelve a
 * programar al terminar cada tick), asi que nunca se acumulan tareas. Si el tick termino despues de su siguiente
 * instante, se cuenta un "tick atrasado" en RegistroEnvios y el siguiente sale de inmediato, SIN rafaga de recuperacion
 * (el tiempo perdido no se recupera). Asi un servidor lento se ve como menos carga ofrecida y ticks atrasados,
 * no como memoria que crece.
 *
 * Las alertas inyectadas que no son criticas (VOLTAGE_SAG, OVERLOAD) viajan en el lote normal; las criticas siguen
 * por la ruta critica / confiable.
 *
 * Terminal Portatil de Campo (opcional, terminalCampo()): "TP-<transformador>". No es una fuente propia ni tiene hilo:
 * este mismo emisor le arma una lectura R12 cada "cadenciaTerminal" ticks (tick % cadencia == 0, desde el tick 0) con el
 * tiempo simulado y el voltaje del macromedidor de ese tick (potencia y energia en 0). El TP esta excluido del
 * sorteo aleatorio del inyector, pero si puede recibir peticiones de la consola.
 */
final class EmisorTransformador implements Runnable {
    private final String transformerId;
    private final List<FuenteDispositivo> fuentes;      // medidores primero y macromedidor al final
    private final InyectorEventos inyector;
    private final CanalEnvio canal;
    private final RegistroEnvios registro;
    private final CodigosEvento codigos;
    private final int loteTamano;
    private final PerfilCarga perfil;
    private final ScheduledExecutorService pool;
    private final long inicioNs;                        // instante (nanoTime) en que empezo la corrida
    private final BooleanSupplier detenido;
    private final Runnable alTerminar;                  // avisa al orquestador que este emisor ya no tiene mas que enviar
    private final EmisorConfiable confiable;            // Reliable Messaging (RMS); null si el destino no lo tiene

    private long proximoNs;                             // instante (nanoTime) en que toca el siguiente tick
    private boolean fin;
    private double segundoRelojNominal;
    private String terminalId;                          // null si este transformador no tiene Terminal de Campo
    private int cadenciaTerminal = 1;
    private long ticks;                                 // ticks ejecutados: decide cuando emite el TP
    private volatile long tsSimulado = Long.MIN_VALUE;  // tsMedicion del ultimo macro leido (reloj simulado)

    /** Activa el Terminal Portatil de Campo de este transformador (llamar antes de arrancar). */
    void terminalCampo(String id, int cadenciaTicks) {
        this.terminalId = id;
        this.cadenciaTerminal = cadenciaTicks;
    }
    void desfase(long ns) { proximoNs = inicioNs + ns; }

    /** Sin ruta confiable: las criticas van por canal.enviarCriticos (destino monolito). */
    EmisorTransformador(String transformerId, List<FuenteDispositivo> fuentes, InyectorEventos inyector,
                        CanalEnvio canal, RegistroEnvios registro, CodigosEvento codigos, int loteTamano,
                        PerfilCarga perfil, ScheduledExecutorService pool, long inicioNs, BooleanSupplier detenido,
                        Runnable alTerminar) {
        this(transformerId, fuentes, inyector, canal, registro, codigos, loteTamano, perfil, pool, inicioNs,
                detenido, alTerminar, null);
    }

    /** Con "confiable" != null (destino distribuida) las criticas se le entregan a el y no al canal. */
    EmisorTransformador(String transformerId, List<FuenteDispositivo> fuentes, InyectorEventos inyector,
                        CanalEnvio canal, RegistroEnvios registro, CodigosEvento codigos, int loteTamano,
                        PerfilCarga perfil, ScheduledExecutorService pool, long inicioNs, BooleanSupplier detenido,
                        Runnable alTerminar, EmisorConfiable confiable) {
        this.confiable = confiable;
        this.transformerId = transformerId;
        this.fuentes = fuentes;
        this.inyector = inyector;
        this.canal = canal;
        this.registro = registro;
        this.codigos = codigos;
        this.loteTamano = loteTamano;
        this.perfil = perfil;
        this.pool = pool;
        this.inicioNs = inicioNs;
        this.detenido = detenido;
        this.alTerminar = alTerminar;
        this.proximoNs = inicioNs;
        registro.emisorCreado();
    }

    /** Programa el primer tick inmediatamente. */
    /** Hora simulada del transformador (tsMedicion del ultimo macro leido); Long.MIN_VALUE antes del primer tick. */
    long tsSimulado() {
        return tsSimulado;
    }

    void arrancar() {
        programar(proximoNs - System.nanoTime());
    }

    private void programar(long retardoNs) {
        try {
            pool.schedule(this, Math.max(0, retardoNs), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            terminar(false);
        }
    }

    @Override
    public void run() {
        boolean continuar = false;
        boolean error = false;
        try {
            if (detenido.getAsBoolean() || fin) return;
            boolean atrasoContado = registro.tickEjecutado(proximoNs, System.nanoTime());
            if (!tick()) return;
            long ahora = System.nanoTime();
            double segundos = (proximoNs - inicioNs) / 1e9;
            proximoNs += perfil.periodoNs(segundos);
            if (ahora > proximoNs) {
                registro.tickDemorado(proximoNs, ahora, atrasoContado);
                proximoNs = ahora; // sin acumular tareas ni recuperar rafagas
            }
            continuar = true;
        } catch (Exception | Error e) {
            error = true;
            System.err.println("[emisor " + transformerId + "] error, el emisor se detiene: " + e);
        } finally {
            if (continuar && !detenido.getAsBoolean()) programar(proximoNs - System.nanoTime());
            else terminar(error);
        }
    }

    private void terminar(boolean error) {
        if (fin) return;
        fin = true;
        try {
            for (FuenteDispositivo f : fuentes) {
                inyector.agotar(f.dispositivoId());
                f.close();
            }
            if (terminalId != null) inyector.agotar(terminalId);
        } finally {
            registro.emisorTerminado(error);
            alTerminar.run();
        }
    }

    /** Un tick: lee, marca, inyecta y envia. Devuelve false si ninguna fuente tenia mas lecturas. */
    private boolean tick() throws IOException {
        double segundoReloj = segundoRelojNominal;
        segundoRelojNominal += perfil.periodoNs(segundoRelojNominal) / 1e9;
        List<Lectura> normales = new ArrayList<>();
        List<Lectura> criticas = new ArrayList<>();
        Lectura macro = null;                                // lectura ORIGINAL del macromedidor en este tick
        for (FuenteDispositivo fuente : fuentes) {
            Lectura original = fuente.siguiente();
            boolean esMacro = fuente == fuentes.get(fuentes.size() - 1);
            if (original == null) {
                inyector.agotar(fuente.dispositivoId());
                if (esMacro && terminalId != null) inyector.agotar(terminalId);
                continue;
            }
            if (esMacro) {
                macro = original;
                tsSimulado = original.tsMedicion;
            }
            clasificar(inyector.aplicar(original, segundoReloj), original, criticas, normales);
        }
        if (terminalId != null && macro != null && ticks % cadenciaTerminal == 0) {
            // Lectura R12 del TP: mismo tiempo simulado y voltaje que el macro; es obligatorio no usar el reloj.
            Lectura base = new Lectura(terminalId, transformerId, macro.tsMedicion, macro.voltajeRms, 0.0, 0.0, "NORMAL", 0L);
            clasificar(inyector.aplicar(base, segundoReloj), base, criticas, normales);
            registro.lecturaTerminal();
        }
        ticks++;
        if (normales.isEmpty() && criticas.isEmpty()) {
            return false;
        }
        enviar(criticas, true);                              // las criticas primero
        enviar(normales, false);
        return true;
    }

    /** Criticas a su lista; las demas al lote normal. Una alerta inyectada no critica ya no necesita metadatos. */
    private void clasificar(Lectura l, Lectura original, List<Lectura> criticas, List<Lectura> normales) {
        if (codigos.categoriaDe(l.codigoEvento).esCritico) {
            criticas.add(l);
        } else {
            if (l != original) inyector.olvidar(l);          // fue inyectada (identidad): los mapas no deben crecer
            normales.add(l);
        }
    }

    private void enviar(List<Lectura> lecturas, boolean criticas) {
        if (criticas && confiable != null) {
            // Ruta confiable: el EmisorConfiable pone la marca de emision, guarda en disco y reintenta hasta el acuse.
            for (Lectura l : lecturas) {
                if (detenido.getAsBoolean()) return;
                // Si no la acepta (lectura invalida o emisor cerrado) el propio EmisorConfiable ya dejo el rastro
                // en el registro (criticas_invalidas / criticas_descartadas) y en stderr.
                confiable.aceptar(l, inyector.codigoOriginal(l), inyector.origen(l), registro.segundoActual());
            }
            return;
        }
        for (int i = 0; i < lecturas.size();) {
            if (detenido.getAsBoolean()) return;
            int finLote = Math.min(lecturas.size(), i + loteTamano);
            Lectura[] lote = lecturas.subList(i, finLote).toArray(new Lectura[0]);
            i = finLote;
            // Reloj de pared: comparar con otro equipo exige relojes sincronizados.
            long segundo = registro.segundoActual();
            long marca = System.currentTimeMillis();
            for (Lectura l : lote) l.tsEmision = marca;
            var resultado = criticas ? canal.enviarCriticos(lote) : canal.enviar(lote);
            registro.registrar(segundo, resultado);
            if (criticas) for (Lectura l : lote) registro.critica(segundo, l,
                    inyector.codigoOriginal(l), inyector.origen(l), resultado);
        }
    }

    @Override
    public String toString() {
        return "EmisorTransformador[" + transformerId + ", fuentes=" + Arrays.toString(
                fuentes.stream().map(FuenteDispositivo::dispositivoId).toArray()) + "]";
    }
}
