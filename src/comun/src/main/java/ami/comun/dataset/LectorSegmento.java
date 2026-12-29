package ami.comun.dataset;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Lee las lineas de telemetria entre dos offsets de bytes [inicio, fin) del archivo.
 * Usa lecturas posicionales (canal.read(buffer, posicion)), que no mueven la posicion del canal.
 * OJO: NO compartir un FileChannel entre hilos que puedan ser interrumpidos: si un hilo es interrumpido
 * dentro de read, Java cierra el canal para todos. CalculadorBalance abre un canal por tarea.
 * El segmento debe empezar en el comienzo de una linea y terminar al final de otra (asi lo da el indice).
 * Acepta fin de linea \n y \r\n.
 */
public final class LectorSegmento {
    // 1 MB: en un disco mecanico compartido cada cambio de flujo mueve el cabezal; con lecturas grandes
    // se hacen menos cambios por MB leido (amortiza el costo del salto entre los trabajadores).
    private static final int TAMANO_BUFFER = 1024 * 1024;

    private final FileChannel canal;
    private final long fin;
    private long posicionLectura;
    private byte[] buffer = new byte[TAMANO_BUFFER];
    private int inicioLinea = 0;   // primer byte aun no entregado
    private int datos = 0;         // bytes validos en el buffer

    public LectorSegmento(FileChannel canal, long inicio, long fin) {
        if (inicio < 0 || fin < inicio) {
            throw new IllegalArgumentException("Segmento invalido: [" + inicio + ", " + fin + ")");
        }
        this.canal = canal;
        this.posicionLectura = inicio;
        this.fin = fin;
    }

    /**
     * Analiza la siguiente linea con el parser dado.
     * @return false cuando el segmento se acabo.
     */
    public boolean siguiente(ParserLinea parser) throws IOException {
        while (true) {
            // 1) buscar un fin de linea en lo que ya esta en memoria
            int salto = buscarSalto();
            if (salto >= 0) {
                int s = inicioLinea;
                inicioLinea = salto + 1;
                if (entregar(parser, s, salto)) {
                    return true;
                }
                continue;                       // linea vacia: seguir con la siguiente
            }
            // 2) no hay mas lineas completas en memoria: leer mas o terminar
            if (posicionLectura >= fin) {
                if (inicioLinea < datos) {      // ultima linea sin fin de linea
                    int s = inicioLinea;
                    inicioLinea = datos;
                    if (entregar(parser, s, datos)) {
                        return true;
                    }
                }
                return false;
            }
            leerMas();
        }
    }

    /** Posicion del siguiente '\n' sin entregar, o -1 si la linea actual aun esta incompleta. */
    private int buscarSalto() {
        for (int i = inicioLinea; i < datos; i++) {
            if (buffer[i] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private boolean entregar(ParserLinea parser, int s, int e) {
        if (e > s && buffer[e - 1] == '\r') {
            e--;
        }
        if (e == s) {
            return false;
        }
        parser.parsear(buffer, s, e);
        return true;
    }

    private void leerMas() throws IOException {
        // compactar: mover la linea incompleta al comienzo del buffer
        int restante = datos - inicioLinea;
        System.arraycopy(buffer, inicioLinea, buffer, 0, restante);
        inicioLinea = 0;
        datos = restante;
        if (datos == buffer.length) {           // linea mas larga que el buffer
            buffer = java.util.Arrays.copyOf(buffer, buffer.length * 2);
        }
        int maximo = (int) Math.min(buffer.length - datos, fin - posicionLectura);
        int n = canal.read(ByteBuffer.wrap(buffer, datos, maximo), posicionLectura);
        if (n < 0) {
            throw new IOException("El archivo termina en el byte " + posicionLectura + " pero el indice esperaba "
                    + "datos hasta el " + fin + ": el indice no corresponde a este archivo");
        } else {
            datos += n;
            posicionLectura += n;
        }
    }
}
