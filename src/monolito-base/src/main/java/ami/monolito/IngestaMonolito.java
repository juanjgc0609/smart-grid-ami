package ami.monolito;

import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Ingesta;
import SmartGrid.Lectura;
import ami.comun.estado.TableroEstado;
import ami.comun.eventos.CategorizadorEventos;
import ami.comun.eventos.CodigosEvento.Categoria;
import ami.comun.eventos.ExtractorCampos;
import ami.comun.eventos.PriorizadorEventos;
import ami.comun.eventos.ReglasEstado;
import ami.comun.persistencia.RepositorioDatos;
import com.zeroc.Ice.Current;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Linea base: ingesta SINCRONA y acoplada (C1+C2+C4+C5+C3+C9 en un solo hilo).
 * recibirLote hace todo en el hilo que atiende la llamada: valida, categoriza, prioriza, guarda en la base,
 * actualiza el estado de la red y notifica a los observadores esperando su respuesta. Solo entonces retorna.
 * No hay colas ni hilos propios: ese acoplamiento es deliberado (es lo que la arquitectura distribuida mejora).
 *
 * Garantias y limites (importante para interpretar el experimento):
 * (a) NO es atomico. guardarLecturas, guardarEventos y guardarEstados son tres transacciones independientes en la
 *     base. Si una falla, las anteriores ya quedaron confirmadas y no se deshacen.
 * (b) Reenviar un lote duplica lecturas: telemetria.lectura no tiene clave unica, asi que la base no detecta el
 *     reenvio (y con RepositorioMemoria tampoco). Por eso el simulador debe contar los reenvios.
 * (c) Candado de orden ("ordenEstado"): cubre reglas.aplicar + guardarEstados + los callbacks sincronos a los
 *     observadores (cada uno con timeout Ami.TimeoutObservadorMs). Existe para preservar el orden de publicacion
 *     entre lotes y para que un estado viejo no sobrescriba en la base a uno mas nuevo. Su costo: los lotes con
 *     cambios de estado se serializan, y con N observadores que no responden un lote puede tardar hasta
 *     N x timeout, ocupando un hilo de Ice.ThreadPool.Server por cada llamada que espera el candado (puede agotarlos).
 * Si guardarEstados falla, el cambio se publica igual al tablero y a los observadores (memoria, tablero y
 * observadores quedan coherentes) y despues se relanza el ErrorAmi.
 * Contadores (definicion):
 *   recibidas              = todas las lecturas que llegaron en lotes (se suma al entrar el lote).
 *   aceptadas / rechazadas = lecturas validas / invalidas de los lotes que terminaron SIN excepcion
 *                            (se suman al final, tras persistir lecturas, eventos y estados).
 *   lecturasEnLotesFallidos= TODAS las lecturas de los lotes que terminaron en excepcion, aunque algunas ya
 *                            esten en la base (por la garantia (a)); esos lotes no suman en aceptadas ni rechazadas.
 *   eventos                = suben cuando la base confirma guardarEventos (no entran en el invariante).
 * Invariante EN REPOSO (sin lotes en curso, p. ej. la fila final):
 *   recibidas = aceptadas + rechazadas + lecturasEnLotesFallidos.
 * No vale en filas periodicas tomadas a mitad de un lote: recibidas ya subio y lo demas todavia no.
 */
public class IngestaMonolito implements Ingesta {

    private final ExtractorCampos extractor;             // C2
    private final CategorizadorEventos categorizador;    // C4
    private final PriorizadorEventos priorizador;        // C5
    private final RepositorioDatos repositorio;          // C3 (JDBC directo, sin ICE intermedio)
    private final ReglasEstado reglas;
    private final TableroEstado tablero;                 // Observer: notificacion sincrona
    private final Object ordenEstado = new Object();     // el estado y la notificacion de un lote no se mezclan con otro

    // Contadores para los experimentos (seguros entre hilos)
    private final AtomicLong lotes = new AtomicLong();
    private final AtomicLong recibidas = new AtomicLong();
    private final AtomicLong aceptadas = new AtomicLong();
    private final AtomicLong rechazadas = new AtomicLong();
    private final AtomicLong eventos = new AtomicLong();
    private final AtomicLong cambiosNotificados = new AtomicLong();
    private final AtomicLong lotesFallidos = new AtomicLong();           // lotes que terminaron en excepcion
    private final AtomicLong lecturasEnLotesFallidos = new AtomicLong(); // lecturas recibidas dentro de esos lotes

    public IngestaMonolito(ExtractorCampos extractor, CategorizadorEventos categorizador,
                           PriorizadorEventos priorizador, RepositorioDatos repositorio,
                           ReglasEstado reglas, TableroEstado tablero) {
        this.extractor = extractor;
        this.categorizador = categorizador;
        this.priorizador = priorizador;
        this.repositorio = repositorio;
        this.reglas = reglas;
        this.tablero = tablero;
    }

    @Override
    public int recibirLote(String idCorrida, Lectura[] lote, Current current) throws ErrorAmi {
        if (lote == null) {
            throw new ErrorAmi("lote nulo");
        }
        lotes.incrementAndGet();
        recibidas.addAndGet(lote.length);
        try {
            return procesar(idCorrida, lote);
        } catch (ErrorAmi | RuntimeException e) {
            // el lote fallo (la base no confirmo algo): queda contado para medir perdidas en el experimento
            lotesFallidos.incrementAndGet();
            lecturasEnLotesFallidos.addAndGet(lote.length);
            throw e;
        }
    }

    /** Todo el trabajo del lote, en el hilo de la llamada. Los contadores se suben solo tras la confirmacion de la base. */
    private int procesar(String idCorrida, Lectura[] lote) throws ErrorAmi {
        // C2: validar
        List<Lectura> validas = new ArrayList<>(lote.length);
        for (Lectura l : lote) {
            if (extractor.validar(l).valida) {
                validas.add(l);
            }
        }

        // C4 y C5: categorizar y priorizar (los de prioridad 1 primero)
        List<EventoRed> hallados = new ArrayList<>();
        for (Lectura l : validas) {
            Optional<EventoRed> e = categorizador.categorizar(l);
            e.ifPresent(ev -> hallados.add(priorizador.asignar(ev)));
        }
        hallados.sort(Comparator.comparingInt(ev -> ev.prioridad));

        // C3: guardar (batch JDBC); si la base falla, el error llega al simulador
        repositorio.guardarLecturas(idCorrida, validas.toArray(new Lectura[0]));
        if (!hallados.isEmpty()) {
            repositorio.guardarEventos(idCorrida, hallados.toArray(new EventoRed[0]));
            eventos.addAndGet(hallados.size());
        }

        // Estado de la red y notificacion a los observadores, todavia dentro de este mismo hilo
        synchronized (ordenEstado) {
            persistirYPublicar(reglas.aplicar(hallados, validas));   // reglas.aplicar muta el estado en memoria
        }
        // El lote termino completo (las tres escrituras confirmadas): solo ahora cuenta como aceptado/rechazado.
        // Si algo fallo antes, el lote entero se cuenta en lecturasEnLotesFallidos (ver recibirLote).
        aceptadas.addAndGet(validas.size());
        rechazadas.addAndGet(lote.length - validas.size());
        return validas.size();
    }

    /**
     * R1.3 -> R4.2: el reporte de una cuadrilla (C7) actualiza el estado de la red y avisa a los observadores con el
     * mismo candado de orden que los lotes, asi no se mezcla con la notificacion de un lote en curso.
     */
    public void aplicarReporte(EventoRed evento, Categoria categoria) throws ErrorAmi {
        synchronized (ordenEstado) {
            persistirYPublicar(reglas.aplicarReporte(evento, categoria));
        }
    }

    /** Guarda y publica los cambios de estado. Se llama con el candado ordenEstado tomado. */
    private void persistirYPublicar(List<EstadoTransformador> cambios) throws ErrorAmi {
        if (cambios.isEmpty()) {
            return;
        }
        EstadoTransformador[] arreglo = cambios.toArray(new EstadoTransformador[0]);
        ErrorAmi falloEstados = null;
        try {
            repositorio.guardarEstados(arreglo);
        } catch (ErrorAmi e) {
            falloEstados = e;
            System.err.println("[monolito] no se pudieron guardar los estados (" + arreglo.length
                    + " cambios); se publican igual: " + e.razon);
        }
        // Se publica siempre: reglas ya cambio el estado en memoria y un reenvio del lote (o del reporte)
        // no volveria a producir este cambio, asi que si no se publica ahora nadie se entera.
        tablero.publicar(arreglo);                   // EntregadorSincrono: espera a cada observador
        cambiosNotificados.addAndGet(arreglo.length);
        if (falloEstados != null) {
            throw falloEstados;                      // quien llamo se entera de que la operacion fallo
        }
    }

    // ---- contadores para el experimento ----
    public long lotes() { return lotes.get(); }
    public long lecturasRecibidas() { return recibidas.get(); }
    public long lecturasAceptadas() { return aceptadas.get(); }
    public long lecturasRechazadas() { return rechazadas.get(); }
    public long eventosDetectados() { return eventos.get(); }
    public long cambiosDeEstadoNotificados() { return cambiosNotificados.get(); }
    public long lotesFallidos() { return lotesFallidos.get(); }
    public long lecturasEnLotesFallidos() { return lecturasEnLotesFallidos.get(); }

    public String resumen() {
        return "lotes=" + lotes() + " recibidas=" + lecturasRecibidas() + " aceptadas=" + lecturasAceptadas()
                + " rechazadas=" + lecturasRechazadas() + " eventos=" + eventosDetectados()
                + " cambiosDeEstado=" + cambiosDeEstadoNotificados()
                + " lotesFallidos=" + lotesFallidos() + " lecturasEnLotesFallidos=" + lecturasEnLotesFallidos();
    }
}
