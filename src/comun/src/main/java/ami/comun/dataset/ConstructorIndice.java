package ami.comun.dataset;

import java.io.BufferedWriter;
import ami.comun.util.Tiempo;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Recorre UNA vez el CSV de telemetria (~757 millones de filas) y escribe:
 *  - indice_telemetria.csv: device_id,mes,offset_inicio,offset_fin,filas (una fila por dispositivo y mes)
 *    y una ultima linea marcadora "#FIN,filas_totales,tamano_csv_bytes". Se escribe primero en un archivo
 *    temporal y se renombra al terminar: un indice de una corrida interrumpida nunca tiene la marca
 *    y IndiceTelemetria.cargar lo rechaza.
 *  - indice_resumen.txt: filas, dispositivos, conteo por codigo_evento y violaciones de monotonia.
 * El archivo real esta ordenado por MES, luego transformador (sus medidores y su macromedidor), luego tiempo:
 * cada dispositivo aparece en un bloque por mes. Un segmento = un bloque (dispositivo, mes).
 * Trabaja sobre bytes (buffer de 1 MB) y no crea Strings por fila.
 * Uso: ConstructorIndice <telemetria.csv> <carpeta de salida>
 */
public final class ConstructorIndice {
    private static final int TAMANO_BUFFER = 1 << 20;
    private static final long CADA_FILAS = 50_000_000L;
    private static final int MAX_EJEMPLOS = 20;

    private final Path csv;
    private final Path salida;
    private final long inicioNanos = System.nanoTime();
    private final ParserLinea parser = new ParserLinea();

    // estado del dispositivo actual
    private byte[] dispositivoPrevio = new byte[64];
    private int longitudPrevio = 0;
    private String nombreDispositivo = null;
    private EstadoDispositivo estadoActual;
    // ultimo timestamp, ultima energia y meses vistos de cada dispositivo (720 entradas): el archivo real
    // esta ordenado por mes, asi que un dispositivo aparece en 12 bloques y la monotonia se verifica ENTRE bloques
    private final Map<String, EstadoDispositivo> dispositivosVistos = new HashMap<>();

    private static final class EstadoDispositivo {
        boolean conFilas = false;
        long ts;
        double energia;
        int mesesVistos = 0;          // mascara de bits: bit m = el mes m ya tuvo un bloque
    }

    // estado del segmento (dispositivo, mes) abierto
    private int mesSegmento = -1;
    private long inicioSegmento;
    private long finSegmento;
    private long filasSegmento;

    // totales
    private long filas = 0;
    private long lineaFisica = 0;
    private long segmentosEscritos = 0;
    private final List<byte[]> codigos = new ArrayList<>();
    private final List<long[]> cuentaCodigos = new ArrayList<>();
    private long violacionesTiempo = 0;
    private long violacionesEnergia = 0;
    private long reaparicionesEnMesNuevo = 0;      // informativo: es el orden normal del archivo real (mes primero)
    private final List<String> ejemplos = new ArrayList<>();
    private BufferedWriter escritorIndice;

    public ConstructorIndice(Path csv, Path salida) {
        this.csv = csv;
        this.salida = salida;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("Uso: ConstructorIndice <telemetria.csv> <carpeta de salida>");
            System.exit(2);
        }
        new ConstructorIndice(Paths.get(args[0]), Paths.get(args[1])).construir();
    }

    /** Hace la pasada completa y deja los dos archivos en la carpeta de salida. */
    public void construir() throws IOException {
        Files.createDirectories(salida);
        Path temporal = salida.resolve(ArchivosDataset.INDICE + ".tmp");
        try (FileChannel canal = FileChannel.open(csv, StandardOpenOption.READ);
             BufferedWriter w = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
            escritorIndice = w;
            w.write("device_id,mes,offset_inicio,offset_fin,filas\n");
            recorrer(canal);
            cerrarSegmento();
            // marcador de indice completo: filas totales y tamano del CSV (detecta un indice de otro archivo)
            w.write(IndiceTelemetria.MARCA_FIN + "," + filas + "," + canal.size() + "\n");
            w.flush();
        }
        // solo ahora existe indice_telemetria.csv: si algo fallo arriba, queda el .tmp y el indice anterior intacto
        try {
            Files.move(temporal, salida.resolve(ArchivosDataset.INDICE), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(temporal, salida.resolve(ArchivosDataset.INDICE), StandardCopyOption.REPLACE_EXISTING);
        }
        escribirResumen(true);
        System.out.println("Listo. Filas: " + filas + ", dispositivos: " + dispositivosVistos.size()
                + ", tiempo total: " + segundos() + " s");
    }

    private void recorrer(FileChannel canal) throws IOException {
        byte[] buf = new byte[TAMANO_BUFFER];
        int datos = 0;          // bytes validos en buf
        long base = 0;          // posicion en el archivo del byte buf[0]
        boolean finArchivo = false;
        while (!finArchivo) {
            if (datos == buf.length) {
                buf = Arrays.copyOf(buf, buf.length * 2);       // linea mas larga que el buffer
            }
            int n = canal.read(ByteBuffer.wrap(buf, datos, buf.length - datos));
            if (n < 0) {
                finArchivo = true;
            } else {
                datos += n;
            }
            int inicioLinea = 0;
            for (int i = 0; i < datos; i++) {
                if (buf[i] == '\n') {
                    procesarLinea(buf, inicioLinea, i, base + inicioLinea, base + i + 1);
                    inicioLinea = i + 1;
                }
            }
            if (finArchivo && inicioLinea < datos) {              // ultima linea sin fin de linea
                procesarLinea(buf, inicioLinea, datos, base + inicioLinea, base + datos);
                inicioLinea = datos;
            }
            // dejar al comienzo del buffer la linea incompleta
            System.arraycopy(buf, inicioLinea, buf, 0, datos - inicioLinea);
            base += inicioLinea;
            datos -= inicioLinea;
        }
    }

    private void procesarLinea(byte[] buf, int ini, int fin, long offsetIni, long offsetFin) throws IOException {
        lineaFisica++;
        if (lineaFisica == 1 && fin - ini >= 3 && (buf[ini] & 0xFF) == 0xEF && (buf[ini + 1] & 0xFF) == 0xBB
                && (buf[ini + 2] & 0xFF) == 0xBF) {
            ini += 3;                                          // marca BOM UTF-8 al inicio del archivo
            offsetIni += 3;
        }
        if (fin > ini && buf[fin - 1] == '\r') {
            fin--;
        }
        if (fin == ini) {
            return;                                            // linea vacia
        }
        if (lineaFisica == 1 && esCabecera(buf, ini, fin)) {
            return;
        }
        int mes;
        long ts;
        double energia;
        try {
            parser.parsear(buf, ini, fin);
            mes = parser.mes();
            ts = parser.tsMs();
            energia = parser.energiaAcumuladaKwh();
        } catch (IllegalArgumentException e) {
            throw new IOException(csv + ", linea " + lineaFisica + ": " + e.getMessage(), e);
        }
        filas++;

        if (nombreDispositivo == null || !parser.dispositivoIgual(dispositivoPrevio, longitudPrevio)) {
            cerrarSegmento();
            if (parser.longitudDispositivo() > dispositivoPrevio.length) {
                dispositivoPrevio = new byte[parser.longitudDispositivo() * 2];
            }
            longitudPrevio = parser.copiarDispositivo(dispositivoPrevio);
            nombreDispositivo = parser.meterId();               // solo al cambiar de bloque (~8.640 veces)
            estadoActual = dispositivosVistos.get(nombreDispositivo);
            if (estadoActual == null) {
                estadoActual = new EstadoDispositivo();
                dispositivosVistos.put(nombreDispositivo, estadoActual);
            } else {
                reaparicionesEnMesNuevo++;                      // normal: vuelve en otro mes; si es el mismo mes falla abajo
            }
        }
        if (estadoActual.conFilas) {                            // monotonia dentro del bloque y entre bloques del dispositivo
            if (ts <= estadoActual.ts) {
                violacionesTiempo++;
                long tsAhora = ts;
                long tsAntes = estadoActual.ts;
                anotar(() -> "linea " + lineaFisica + ": " + nombreDispositivo + " timestamp no creciente ("
                        + Tiempo.formato(tsAhora) + " despues de " + Tiempo.formato(tsAntes) + ")");
            }
            if (energia < estadoActual.energia) {
                violacionesEnergia++;
                double energiaAhora = energia;
                double energiaAntes = estadoActual.energia;
                anotar(() -> "linea " + lineaFisica + ": " + nombreDispositivo + " energia decrece ("
                        + energiaAhora + " despues de " + energiaAntes + ")");
            }
        }
        estadoActual.conFilas = true;
        estadoActual.ts = ts;
        estadoActual.energia = energia;

        if (mes != mesSegmento) {
            cerrarSegmento();
            // un (dispositivo, mes) debe aparecer en UN solo bloque; dos bloques del mismo mes es un error de datos
            if ((estadoActual.mesesVistos & (1 << mes)) != 0) {
                throw new IOException(csv + ", linea " + lineaFisica + ": " + nombreDispositivo
                        + " aparece en dos bloques del mes " + mes + ": el archivo no esta agrupado por dispositivo y mes");
            }
            estadoActual.mesesVistos |= 1 << mes;
            mesSegmento = mes;
            inicioSegmento = offsetIni;
            filasSegmento = 0;
        }
        finSegmento = offsetFin;
        filasSegmento++;

        contarCodigo();

        if (filas % CADA_FILAS == 0) {
            escritorIndice.flush();
            escribirResumen(false);
            System.out.println("Progreso: " + filas + " filas, " + segundos() + " s");
        }
    }

    private static boolean esCabecera(byte[] buf, int ini, int fin) {
        byte[] prefijo = "meter_id".getBytes(StandardCharsets.US_ASCII);
        if (fin - ini < prefijo.length) {
            return false;
        }
        for (int i = 0; i < prefijo.length; i++) {
            if (buf[ini + i] != prefijo[i]) {
                return false;
            }
        }
        return true;
    }

    /** Escribe la fila del segmento (dispositivo, mes) que estaba abierto. */
    private void cerrarSegmento() throws IOException {
        if (filasSegmento > 0) {
            escritorIndice.write(nombreDispositivo + "," + mesSegmento + "," + inicioSegmento + ","
                    + finSegmento + "," + filasSegmento + "\n");
            segmentosEscritos++;
        }
        filasSegmento = 0;
        mesSegmento = -1;
    }

    private void contarCodigo() {
        for (int i = 0; i < codigos.size(); i++) {
            if (parser.codigoEs(codigos.get(i))) {
                cuentaCodigos.get(i)[0]++;
                return;
            }
        }
        codigos.add(parser.codigoBytes());
        cuentaCodigos.add(new long[] {1});
    }

    /** El texto solo se construye si todavia hay cupo: las violaciones pueden ser millones. */
    private void anotar(Supplier<String> texto) {
        if (ejemplos.size() < MAX_EJEMPLOS) {
            ejemplos.add(texto.get());
        }
    }

    private String segundos() {
        return String.format(Locale.ROOT, "%.1f", (System.nanoTime() - inicioNanos) / 1e9);
    }

    private void escribirResumen(boolean completo) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(completo ? "ESTADO: completo\n" : "ESTADO: parcial (el proceso sigue corriendo)\n");
        sb.append("archivo: ").append(csv).append('\n');
        sb.append("filas_totales: ").append(filas).append('\n');
        sb.append("dispositivos: ").append(dispositivosVistos.size()).append('\n');
        sb.append("segmentos_dispositivo_mes: ").append(segmentosEscritos).append('\n');
        sb.append("conteo_por_codigo_evento:\n");
        for (int i = 0; i < codigos.size(); i++) {
            sb.append("  ").append(new String(codigos.get(i), StandardCharsets.UTF_8)).append(": ")
                    .append(cuentaCodigos.get(i)[0]).append('\n');
        }
        sb.append("violaciones_timestamp_no_creciente: ").append(violacionesTiempo).append('\n');
        sb.append("violaciones_energia_decreciente: ").append(violacionesEnergia).append('\n');
        sb.append("reapariciones_de_dispositivo_en_mes_nuevo (normal, orden mes-primero): ")
                .append(reaparicionesEnMesNuevo).append('\n');
        sb.append("primeros_casos (maximo ").append(MAX_EJEMPLOS).append("):\n");
        for (String e : ejemplos) {
            sb.append("  ").append(e).append('\n');
        }
        sb.append("tiempo_s: ").append(segundos()).append('\n');
        Files.writeString(salida.resolve(ArchivosDataset.INDICE_RESUMEN), sb.toString(), StandardCharsets.UTF_8);
    }
}
