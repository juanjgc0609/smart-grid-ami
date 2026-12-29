package ami.comun.dataset;

import SmartGrid.Segmento;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Indice de la telemetria: para cada (dispositivo, mes) guarda donde empiezan y terminan sus filas
 * en el CSV (offsets en bytes) y cuantas son. Lo construye ConstructorIndice en una sola pasada.
 * Es de solo lectura despues de cargarlo, asi que varios hilos pueden consultarlo.
 */
public final class IndiceTelemetria {
    // por dispositivo: matriz [mes 0..12][0=inicio, 1=fin, 2=filas]; filas = 0 significa "sin datos"
    private final Map<String, long[][]> segmentos = new HashMap<>();
    private long filasTotales = 0;
    private long tamanoCsvBytes = -1;            // el que declara la marca final; -1 si se armo a mano

    /** Prefijo de la ultima linea del archivo del indice: "#FIN,filas_totales,tamano_csv_bytes". */
    public static final String MARCA_FIN = "#FIN";

    /**
     * Carga indice_telemetria.csv de la carpeta de salida del ConstructorIndice.
     * Exige la marca final: sin ella el indice esta incompleto (la construccion se interrumpio) y lanza IOException.
     * No comprueba contra ningun CSV; para eso use cargar(carpetaIndice, csv).
     */
    public static IndiceTelemetria cargar(Path carpetaIndice) throws IOException {
        Path archivo = carpetaIndice.resolve(ArchivosDataset.INDICE);
        List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
        IndiceTelemetria indice = new IndiceTelemetria();
        boolean conMarca = false;
        for (int i = 1; i < lineas.size(); i++) {            // la linea 0 es la cabecera
            String linea = lineas.get(i).trim();
            if (linea.isEmpty()) {
                continue;
            }
            if (conMarca) {
                throw new IOException(archivo + ", linea " + (i + 1) + ": hay datos despues de la marca "
                        + MARCA_FIN + ": " + linea);
            }
            String[] c = linea.split(",", -1);
            if (linea.startsWith(MARCA_FIN)) {
                if (c.length != 3) {
                    throw new IOException(archivo + ", linea " + (i + 1) + ": marca mal formada: " + linea);
                }
                long filasMarca = numero(archivo, i, c[1]);
                indice.tamanoCsvBytes = numero(archivo, i, c[2]);
                if (filasMarca != indice.filasTotales) {
                    throw new IOException(archivo + ": la marca dice " + filasMarca + " filas pero los segmentos suman "
                            + indice.filasTotales + ": el indice esta corrupto");
                }
                conMarca = true;
                continue;
            }
            if (c.length != 5) {
                throw new IOException(archivo + ", linea " + (i + 1) + ": se esperaban 5 columnas: " + linea);
            }
            indice.agregar(c[0], (int) numero(archivo, i, c[1]), numero(archivo, i, c[2]), numero(archivo, i, c[3]),
                    numero(archivo, i, c[4]));
        }
        if (!conMarca) {
            throw new IOException(archivo + " esta incompleto: falta la linea final " + MARCA_FIN
                    + ",<filas>,<bytes> (la construccion del indice no termino). Vuelva a correr construirIndice.");
        }
        return indice;
    }

    /** Como cargar(carpetaIndice), y ademas exige que el CSV tenga el mismo tamano con que se construyo el indice. */
    public static IndiceTelemetria cargar(Path carpetaIndice, Path csv) throws IOException {
        IndiceTelemetria indice = cargar(carpetaIndice);
        long real = Files.size(csv);
        if (real != indice.tamanoCsvBytes) {
            throw new IOException("El indice en " + carpetaIndice + " se construyo para un CSV de "
                    + indice.tamanoCsvBytes + " bytes y " + csv + " tiene " + real
                    + ": es otro archivo (o cambio). Vuelva a correr construirIndice.");
        }
        return indice;
    }

    private static long numero(Path archivo, int indiceLinea, String texto) throws IOException {
        try {
            return Long.parseLong(texto.trim());
        } catch (NumberFormatException e) {
            throw new IOException(archivo + ", linea " + (indiceLinea + 1) + ": numero invalido '" + texto + "'");
        }
    }

    /** Registra un segmento (lo usan el cargador y las pruebas). */
    public void agregar(String dispositivo, int mes, long inicio, long fin, long filas) {
        if (mes < 1 || mes > 12) {
            throw new IllegalArgumentException("Mes fuera de rango en el indice: " + mes);
        }
        long[][] porMes = segmentos.computeIfAbsent(dispositivo, k -> new long[13][3]);
        if (porMes[mes][2] != 0) {
            throw new IllegalStateException("El dispositivo " + dispositivo + " tiene dos segmentos para el mes "
                    + mes + ": la telemetria no esta agrupada por dispositivo y mes");
        }
        porMes[mes][0] = inicio;
        porMes[mes][1] = fin;
        porMes[mes][2] = filas;
        filasTotales += filas;
    }

    /** Segmento de bytes del dispositivo en un mes; null si no hay filas. */
    public Segmento segmento(String dispositivo, int mes) {
        long[][] porMes = segmentos.get(dispositivo);
        if (porMes == null || mes < 1 || mes > 12 || porMes[mes][2] == 0) {
            return null;
        }
        return new Segmento(dispositivo, porMes[mes][0], porMes[mes][1]);
    }

    /**
     * Un segmento por cada mes de mesDesde a mesHasta en que el dispositivo tiene filas, en orden de mes
     * (lista vacia si no hay ninguno). NO se pueden unir en un solo rango: el archivo real esta ordenado por mes
     * y luego por transformador, asi que entre dos meses de un mismo dispositivo hay filas de otros dispositivos.
     */
    public List<Segmento> segmentos(String dispositivo, int mesDesde, int mesHasta) {
        List<Segmento> lista = new ArrayList<>();
        for (int m = Math.max(1, mesDesde); m <= Math.min(12, mesHasta); m++) {
            Segmento s = segmento(dispositivo, m);
            if (s != null) {
                lista.add(s);
            }
        }
        return lista;
    }

    /** Filas del dispositivo en ese mes (0 si no hay). */
    public long filas(String dispositivo, int mes) {
        long[][] porMes = segmentos.get(dispositivo);
        return porMes == null || mes < 1 || mes > 12 ? 0 : porMes[mes][2];
    }

    /** Tamano del CSV que declara la marca final (-1 si el indice se armo con agregar). */
    public long tamanoCsvBytes() {
        return tamanoCsvBytes;
    }

    public long filasTotales() {
        return filasTotales;
    }

    public Set<String> dispositivos() {
        return segmentos.keySet();
    }
}
