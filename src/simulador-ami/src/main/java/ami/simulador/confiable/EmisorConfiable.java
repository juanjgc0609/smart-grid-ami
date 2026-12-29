package ami.simulador.confiable;

import SmartGrid.Lectura;
import SmartGrid.SenalCritica;
import ami.comun.persistencia.SerializadorLectura;
import ami.simulador.canal.CanalEnvio;
import ami.simulador.canal.ResultadoConfiable;
import ami.simulador.metricas.RegistroEnvios;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reliable Messaging: RMS (Reliable Messaging Source) del simulador.
 * Cada critica que llega a aceptar() recibe un idMensaje = idCorrida-meterId-seq, se guarda en la BandejaSalida
 * (PersistentStore, disco) y queda pendiente. Un unico hilo propio la entrega por el canal (entregarConfiable) y
 * la reintenta cada ReintentoMs hasta que el receptor confirma su id; solo entonces se borra de la bandeja.
 * La marca tsEmision se fija una vez, en la primera emision: la latencia incluye el corte y los reintentos.
 *
 * Sincronizacion: un candado protege el mapa de pendientes y el estado "cerrado"; la llamada de red se hace
 * SIN el candado y siempre en el hilo propio (los hilos de los transformadores nunca esperan a la red).
 * El canal que recibe debe ser el CanalConFallos (el enlace con fallos queda por debajo de este emisor), asi cada
 * reintento cruza de nuevo el enlace con fallos.
 */
public final class EmisorConfiable {
    private static final long ESPERA_HILO_AL_CERRAR_SEG = 10;

    /** Una critica que espera su confirmacion. */
    private static final class Pendiente {
        final SenalCritica senal;
        final String original;       // codigo antes de la inyeccion (para el CSV)
        final String origen;         // REAL, INYECTADO_* o RECARGADA_OUTBOX
        final long segundo;          // segundo de la corrida en que se emitio (para el CSV por segundo)
        int intentos;                // veces que se ha entregado al canal (en esta ejecucion)
        boolean intentada;
        long ultimoIntentoNs;

        Pendiente(SenalCritica senal, String original, String origen, long segundo) {
            this.senal = senal;
            this.original = original;
            this.origen = origen;
            this.segundo = segundo;
        }
    }

    private final CanalEnvio canal;
    private final BandejaSalida bandeja;
    private final RegistroEnvios registro;
    private final String idCorrida;
    private final long reintentoNs;
    private final int loteConfiable;

    private final Object candado = new Object();
    private final Map<String, Pendiente> pendientes = new LinkedHashMap<>();   // idMensaje -> pendiente (orden de llegada)
    private boolean cerrado;
    private final AtomicBoolean pasadaSolicitada = new AtomicBoolean();
    private final ScheduledExecutorService hilo;

    /**
     * Recarga lo que haya en la bandeja de esta corrida (reinicio con el mismo idCorrida) y arranca el hilo.
     * El canal debe ser el CanalConFallos (que a su vez envuelve al canal real).
     */
    public EmisorConfiable(CanalEnvio canal, BandejaSalida bandeja, RegistroEnvios registro, String idCorrida,
                           long reintentoMs, int loteConfiable) {
        this.canal = canal;
        this.bandeja = bandeja;
        this.registro = registro;
        this.idCorrida = idCorrida;
        this.reintentoNs = reintentoMs * 1_000_000L;
        this.loteConfiable = loteConfiable;
        for (BandejaSalida.Guardada g : bandeja.cargarTodas()) {
            // el origen deja claro que es recargada y conserva el de la inyeccion (REAL, INYECTADO_*)
            pendientes.put(g.senal().idMensaje, new Pendiente(g.senal(), g.codigoOriginal(),
                    "RECARGADA_OUTBOX:" + g.origen(), registro.segundoActual()));
        }
        if (!pendientes.isEmpty()) {
            System.out.println("[emisor-confiable] " + pendientes.size() + " senales recargadas de " + bandeja.carpeta());
        }
        hilo = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "emisor-confiable");
            t.setDaemon(true);
            return t;
        });
        hilo.scheduleWithFixedDelay(this::pasada, reintentoMs, reintentoMs, TimeUnit.MILLISECONDS);
        if (!pendientes.isEmpty()) solicitarPasada();
    }

    /**
     * Recibe una critica de un hilo de transformador: le asigna identificador, la guarda en disco y la deja pendiente.
     * No hace llamadas de red. "original" y "origen" solo sirven para el CSV de resultados.
     * Devuelve false si la critica no se acepta: emisor cerrado o lectura invalida. Una lectura invalida NO se
     * manda por la ruta confiable (el receptor la confirmaria y la descartaria en silencio): se avisa por stderr
     * y queda como fila INVALIDA en el CSV.
     *
     * La E/S de disco (seq y .msg) se hace SIN el candado; la senal solo se vuelve visible para la pasada
     * (se agrega a pendientes) cuando su .msg ya esta en disco.
     */
    public boolean aceptar(Lectura critica, String original, String origen, long segundo) {
        String motivo = SerializadorLectura.motivoInvalido(critica);
        if (motivo != null) {
            System.err.println("[emisor-confiable] critica invalida, no se envia por la ruta confiable: " + motivo);
            registro.criticaInvalida(segundo, critica, original, origen);
            return false;
        }
        synchronized (candado) {
            if (cerrado) return rechazarPorCierre(critica);
        }
        long seq = bandeja.siguienteSeq(critica.meterId);
        SenalCritica senal = new SenalCritica(idCorrida + "-" + critica.meterId + "-" + seq, critica.meterId, seq, critica);
        critica.tsEmision = System.currentTimeMillis();           // primera (y unica) marca de emision
        try {
            bandeja.guardar(senal, original, origen);              // ANTES de que la pasada pueda enviarla
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("[emisor-confiable] no se pudo guardar " + senal.idMensaje + " en disco: " + e
                    + " (se envia igual, sin proteccion ante reinicio)");
        }
        synchronized (candado) {
            if (cerrado) return rechazarPorCierre(critica);        // si ya se guardo, se reenviara al reiniciar
            pendientes.put(senal.idMensaje, new Pendiente(senal, original, origen, segundo));
        }
        solicitarPasada();
        return true;
    }

    private boolean rechazarPorCierre(Lectura critica) {
        System.err.println("[emisor-confiable] emisor cerrado: critica de " + critica.meterId + " descartada");
        registro.criticaDescartada();                              // rastro en el resumen (criticas_descartadas)
        return false;
    }

    /** Cantidad de criticas que aun esperan confirmacion. */
    public int pendientes() {
        synchronized (candado) { return pendientes.size(); }
    }

    /** Pide una pasada al hilo propio (varias peticiones seguidas se juntan en una). */
    private void solicitarPasada() {
        if (pasadaSolicitada.compareAndSet(false, true)) {
            try {
                hilo.execute(this::pasada);
            } catch (RejectedExecutionException e) {
                pasadaSolicitada.set(false);
            }
        }
    }

    /** Una pasada: entrega por tandas todo lo que toque. Ninguna excepcion sale de aqui (no debe morir el hilo). */
    private void pasada() {
        pasadaSolicitada.set(false);
        try {
            long inicioNs = System.nanoTime();
            while (tanda(inicioNs)) { /* sigue mientras haya senales que tocan y el canal responda */ }
        } catch (Throwable t) {
            System.err.println("[emisor-confiable] error en la pasada, el hilo sigue: " + t);
        }
    }

    /**
     * Una tanda: hasta LoteConfiable senales que nunca se intentaron o cuyo ultimo intento fue hace >= ReintentoMs.
     * Todas las de la tanda llevan el mismo numero de intento (el canal usa un solo numero por llamada).
     * Devuelve true si hay que seguir con otra tanda en esta pasada.
     */
    private boolean tanda(long inicioPasadaNs) {
        List<Pendiente> tanda = new ArrayList<>();
        int intento = 0;
        synchronized (candado) {
            for (Pendiente p : pendientes.values()) {
                if (tanda.size() >= loteConfiable) break;
                boolean toca = !p.intentada || inicioPasadaNs - p.ultimoIntentoNs >= reintentoNs;
                if (!toca) continue;
                if (tanda.isEmpty()) intento = p.intentos + 1;
                else if (p.intentos + 1 != intento) continue;
                tanda.add(p);
            }
            long ahora = System.nanoTime();
            for (Pendiente p : tanda) {
                p.intentos++;
                p.intentada = true;
                p.ultimoIntentoNs = ahora;
            }
        }
        if (tanda.isEmpty()) return false;

        SenalCritica[] senales = new SenalCritica[tanda.size()];
        for (int i = 0; i < senales.length; i++) senales[i] = tanda.get(i).senal;
        ResultadoConfiable r;
        try {
            r = canal.entregarConfiable(senales, intento);          // llamada de red, sin el candado
        } catch (Exception e) {
            System.err.println("[emisor-confiable] el canal lanzo una excepcion: " + e);
            r = ResultadoConfiable.fallido();
        }

        long acuseMs = System.currentTimeMillis();
        for (String id : r.idsConfirmados) {
            Pendiente p;
            synchronized (candado) { p = pendientes.remove(id); }
            if (p == null) continue;                                // id desconocido o ya confirmado
            try {
                bandeja.borrar(id);                                 // solo ahora se borra el archivo
            } catch (IOException | IllegalArgumentException e) {
                System.err.println("[emisor-confiable] no se pudo borrar " + id + ": " + e);
            }
            registro.criticaConfiable(p.segundo, p.senal.lectura, p.senal.seq, p.original, p.origen, true,
                    p.intentos, acuseMs - p.senal.lectura.tsEmision);
        }
        synchronized (candado) {
            if (pendientes.isEmpty()) candado.notifyAll();         // avisa a cerrar()
        }
        return !r.fallo;
    }

    /**
     * Deja de aceptar, espera hasta esperaMs a que se confirme lo pendiente y detiene el hilo. Lo que no se confirmo
     * se registra como SIN_CONFIRMAR; sus archivos NO se borran (se reenviaran al reiniciar con el mismo idCorrida).
     * Idempotente.
     */
    public void cerrar(long esperaMs) {
        synchronized (candado) {
            if (cerrado) return;
            cerrado = true;
            long limiteNs = System.nanoTime() + esperaMs * 1_000_000L;
            try {
                while (!pendientes.isEmpty()) {
                    long restoMs = (limiteNs - System.nanoTime()) / 1_000_000L;
                    if (restoMs <= 0) break;
                    solicitarPasada();
                    candado.wait(Math.min(restoMs, 50));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        hilo.shutdown();                       // cancela las pasadas periodicas; deja terminar la que este en curso
        try {
            if (!hilo.awaitTermination(ESPERA_HILO_AL_CERRAR_SEG, TimeUnit.SECONDS)) {
                System.err.println("[emisor-confiable] el hilo no termino en " + ESPERA_HILO_AL_CERRAR_SEG + " s");
                hilo.shutdownNow();
            }
        } catch (InterruptedException e) {
            hilo.shutdownNow();
            Thread.currentThread().interrupt();
        }
        synchronized (candado) {
            for (Pendiente p : pendientes.values()) {
                registro.criticaConfiable(p.segundo, p.senal.lectura, p.senal.seq, p.original, p.origen, false,
                        p.intentos, -1);
            }
            if (!pendientes.isEmpty()) {
                System.err.println("[emisor-confiable] " + pendientes.size() + " criticas SIN_CONFIRMAR; siguen en " + bandeja.carpeta());
            }
            pendientes.clear();
        }
    }
}
