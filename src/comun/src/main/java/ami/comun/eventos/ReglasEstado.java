package ami.comun.eventos;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import ami.comun.dominio.MapaTopologia;
import ami.comun.eventos.CodigosEvento.Categoria;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reglas de estado de la red (alimenta al Observer): mantiene en memoria el estado de cada
 * transformador y, dado un lote, devuelve SOLO los estados que cambiaron.
 *
 * Reglas (de mayor a menor gravedad):
 *   corte (Last Gasp)           -> SinServicio
 *   fraude                      -> Critico
 *   sobrecarga                  -> Alerta
 *   caida de tension / desconocido -> Alerta
 * - El estado no baja de gravedad por un evento menos grave ni por una lectura normal...
 * - ... salvo que pasen ventanaNormalizacionMs sin eventos (medido sobre tsMedicion): entonces
 *   la siguiente lectura (normal o con evento) parte de Normal.
 * Los eventos de un transformador que no esta en la topologia se ignoran (y se cuentan en eventosIgnorados())
 * para que el mapa de estados no crezca con ids basura.
 * Segura entre hilos: los metodos publicos son synchronized (basta con 80 transformadores y lotes pequenos).
 */
public class ReglasEstado {

    /** Estado interno de un transformador. */
    private static final class Estado {
        EstadoOperativo estado = EstadoOperativo.Normal;
        String ultimoEvento = "NORMAL";
        long tsUltimoEvento = Long.MIN_VALUE / 2; // tsMedicion del ultimo evento (para la ventana)
        long tsMedicion;
        long tsEmisionOrigen;
    }

    private final MapaTopologia mapa;
    private final CodigosEvento codigos;
    private final long ventanaNormalizacionMs;
    private final Map<String, Estado> estados = new HashMap<>();
    private long eventosIgnorados = 0;       // eventos de transformadores que no estan en la topologia

    public ReglasEstado(MapaTopologia mapa, CodigosEvento codigos, long ventanaNormalizacionMs) {
        this.mapa = mapa;
        this.codigos = codigos;
        this.ventanaNormalizacionMs = ventanaNormalizacionMs;
    }

    /** Solo eventos (no se normaliza nada). */
    public synchronized List<EstadoTransformador> aplicar(List<EventoRed> eventos) {
        return aplicar(eventos, new ArrayList<>());
    }

    /**
     * Procesa un lote: primero los eventos y despues las lecturas normales (que pueden normalizar).
     * Devuelve los transformadores cuyo estado operativo cambio respecto al inicio del lote.
     */
    public synchronized List<EstadoTransformador> aplicar(List<EventoRed> eventos, List<Lectura> lecturas) {
        Map<String, EstadoOperativo> antes = new LinkedHashMap<>(); // estado al empezar el lote

        for (EventoRed e : eventos) {
            aplicarEvento(e, estadoDe(codigos.categoriaDe(e.codigoEvento)), antes);
        }

        for (Lectura l : lecturas) {
            if (codigos.categoriaDe(l.codigoEvento) != Categoria.NORMAL) {
                continue;
            }
            Estado s = estados.get(l.transformerId);
            if (s == null || s.estado == EstadoOperativo.Normal) {
                continue;
            }
            antes.putIfAbsent(l.transformerId, s.estado);
            if (normalizarSiVencio(s, l.tsMedicion)) {
                s.tsMedicion = l.tsMedicion;
                s.tsEmisionOrigen = l.tsEmision;
            }
        }

        return cambios(antes);
    }

    /**
     * Reporte de cuadrilla (R1.3 -> R4.2, ver AlarmaReporteCampo): un evento cuya categoria ya se decidio fuera de la
     * tabla de codigos. Sigue la misma regla que los eventos de los medidores: solo sube la gravedad y la ventana de
     * normalizacion cuenta desde e.tsMedicion. Devuelve el cambio de estado, o una lista vacia si no hubo cambio.
     */
    public synchronized List<EstadoTransformador> aplicarReporte(EventoRed e, Categoria categoria) {
        Map<String, EstadoOperativo> antes = new LinkedHashMap<>();
        aplicarEvento(e, estadoDe(categoria), antes);
        return cambios(antes);
    }

    /** Un evento con su estado derivado; anota en "antes" el estado previo del transformador. */
    private void aplicarEvento(EventoRed e, EstadoOperativo derivado, Map<String, EstadoOperativo> antes) {
        if (derivado == EstadoOperativo.Normal) {
            return;
        }
        if (!mapa.existeTransformador(e.transformerId)) {
            eventosIgnorados++;
            return;
        }
        Estado s = estados.computeIfAbsent(e.transformerId, k -> new Estado());
        antes.putIfAbsent(e.transformerId, s.estado);
        normalizarSiVencio(s, e.tsMedicion);
        if (gravedad(derivado) > gravedad(s.estado)) {
            s.estado = derivado;
            s.ultimoEvento = e.codigoEvento;
            s.tsMedicion = e.tsMedicion;
            s.tsEmisionOrigen = e.tsEmision;
        }
        s.tsUltimoEvento = Math.max(s.tsUltimoEvento, e.tsMedicion);
    }

    /** Los transformadores cuyo estado operativo es distinto del anotado en "antes". */
    private List<EstadoTransformador> cambios(Map<String, EstadoOperativo> antes) {
        List<EstadoTransformador> cambios = new ArrayList<>();
        for (Map.Entry<String, EstadoOperativo> par : antes.entrySet()) {
            Estado s = estados.get(par.getKey());
            if (s.estado != par.getValue()) {
                cambios.add(new EstadoTransformador(par.getKey(), nvl(mapa.circuitoDe(par.getKey())),
                        nvl(mapa.zonaDe(par.getKey())), s.estado, s.ultimoEvento, s.tsMedicion, s.tsEmisionOrigen));
            }
        }
        return cambios;
    }

    /**
     * Tolerancia a fallos: carga el estado guardado tras un reinicio. Solo toma transformadores de la
     * topologia con estado distinto de Normal; el reloj de la ventana de normalizacion parte de su tsMedicion,
     * asi una lectura normal posterior lo normaliza igual que si no hubiera habido reinicio. Devuelve cuantos cargo.
     */
    public synchronized int cargar(EstadoTransformador[] guardados) {
        int cargados = 0;
        for (EstadoTransformador g : guardados) {
            if (g.estado == EstadoOperativo.Normal || g.estado == EstadoOperativo.SinDatos
                    || !mapa.existeTransformador(g.transformerId)) {
                continue;
            }
            Estado s = estados.computeIfAbsent(g.transformerId, k -> new Estado());
            s.estado = g.estado;
            s.ultimoEvento = g.ultimoEvento;
            s.tsMedicion = g.tsMedicion;
            s.tsEmisionOrigen = g.tsEmisionOrigen;
            s.tsUltimoEvento = g.tsMedicion;
            cargados++;
        }
        return cargados;
    }

    /** Cuantos eventos se descartaron por traer un transformador desconocido. */
    public synchronized long eventosIgnorados() {
        return eventosIgnorados;
    }

    /** Estado actual de un transformador (Normal si nunca ha tenido eventos). */
    public synchronized EstadoOperativo estadoActual(String transformerId) {
        Estado s = estados.get(transformerId);
        return s == null ? EstadoOperativo.Normal : s.estado;
    }

    /** Si pasaron ventanaNormalizacionMs desde el ultimo evento, vuelve a Normal. Devuelve true si lo hizo. */
    private boolean normalizarSiVencio(Estado s, long ahora) {
        if (s.estado != EstadoOperativo.Normal && ahora - s.tsUltimoEvento >= ventanaNormalizacionMs) {
            s.estado = EstadoOperativo.Normal;
            s.ultimoEvento = "NORMAL";
            return true;
        }
        return false;
    }

    // EstadoOperativo segun la gravedad de la categoria (posicion = Categoria.gravedad)
    private static final EstadoOperativo[] ESTADO_POR_GRAVEDAD = {
        EstadoOperativo.Normal, EstadoOperativo.Alerta, EstadoOperativo.Critico, EstadoOperativo.SinServicio};

    private static EstadoOperativo estadoDe(Categoria c) {
        return ESTADO_POR_GRAVEDAD[c.gravedad];
    }

    private static int gravedad(EstadoOperativo e) {
        for (int g = 0; g < ESTADO_POR_GRAVEDAD.length; g++) {
            if (ESTADO_POR_GRAVEDAD[g] == e) {
                return g;
            }
        }
        return 0;                                // SinDatos no sube ni baja nada
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
