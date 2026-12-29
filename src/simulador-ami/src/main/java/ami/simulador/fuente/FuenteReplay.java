package ami.simulador.fuente;

import SmartGrid.Lectura;
import SmartGrid.Segmento;
import ami.comun.dataset.LectorSegmento;
import ami.comun.dataset.ParserLinea;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.List;

/**
 * Replay: reproduce las lecturas REALES de un dispositivo leyendo el CSV por el indice.
 * IndiceTelemetria da un segmento por mes que cubre la ventana; se recorren en orden de mes. Dentro de cada
 * segmento (bloque dispositivo-mes) las filas estan ordenadas por tiempo; entre segmentos el orden lo da el mes.
 * Se descartan las filas anteriores a "desde" y se termina en la primera fila con timestamp >= "hasta"
 * (ventana [desde, hasta)).
 * El FileChannel lo abre quien crea la fuente (uno por transformador, usado solo por su emisor);
 * no se comparte con otros emisores porque una interrupcion dentro de read() cerraria el canal de todos.
 */
public final class FuenteReplay implements FuenteDispositivo {
    private final String dispositivoId;
    private final FileChannel canal;
    private final List<Segmento> segmentos;    // en orden de mes; vacia si no hay datos en la ventana
    private int siguienteSegmento = 0;
    private LectorSegmento lector;             // el del segmento en curso; null si aun no se abre
    private final ParserLinea parser = new ParserLinea();
    private final long desdeMs;
    private final long hastaMs;
    private boolean terminada;
    private Lectura preparada;

    private boolean posicionada;
    public void posicionar() throws IOException {
        if (!posicionada) { preparada = siguiente(); posicionada = true; }
    }

    /** @param segmentos bytes del dispositivo en los meses de la ventana, en orden de mes (puede estar vacia) */
    public FuenteReplay(String dispositivoId, FileChannel canal, List<Segmento> segmentos, long desdeMs, long hastaMs) {
        this.dispositivoId = dispositivoId;
        this.canal = canal;
        this.segmentos = segmentos;
        this.desdeMs = desdeMs;
        this.hastaMs = hastaMs;
        this.terminada = segmentos.isEmpty();
    }

    @Override
    public String dispositivoId() {
        return dispositivoId;
    }

    @Override
    public Lectura siguiente() throws IOException {
        if (preparada != null) { Lectura l = preparada; preparada = null; return l; }
        while (!terminada) {
            if (lector == null) {
                if (siguienteSegmento >= segmentos.size()) {
                    terminada = true;
                    break;
                }
                Segmento s = segmentos.get(siguienteSegmento++);
                lector = new LectorSegmento(canal, s.offsetInicio, s.offsetFin);
            }
            if (!lector.siguiente(parser)) {
                lector = null;                  // se acabo el bloque de este mes: pasar al siguiente
                continue;
            }
            long ts = parser.tsMs();
            if (ts < desdeMs) {
                continue;                       // aun antes de la ventana
            }
            if (ts >= hastaMs) {
                terminada = true;               // los meses vienen en orden y dentro del bloque por tiempo: ya no hay mas
                return null;
            }
            return parser.aLectura();
        }
        return null;
    }

    @Override
    public void close() {
        try {
            canal.close();                       // cerrar un canal ya cerrado no hace nada
        } catch (IOException e) {
            // no hay nada util que hacer al cerrar
        }
    }
}
