package ami.simulador.inyeccion;

import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bitacora de los eventos que el simulador INYECTO (no vienen del dataset). Sirve para medir la latencia de las
 * senales criticas: cada fila trae la marca de emision (tsEmision, ms epoch) de la lectura marcada, que se compara
 * con la marca de recepcion en el sistema bajo prueba. En el informe estos eventos NUNCA se presentan como datos del dataset.
 * Segura entre hilos: la escriben varios emisores.
 */
public final class RegistroInyecciones {
    private static final int IMPRESAS = 5;           // solo las primeras se imprimen en consola

    private static final class Fila {
        final long orden;
        final double segundoReloj;
        final Lectura lectura;
        final long tsMedicion;
        final String meterId;
        final String transformerId;
        final String codigoOriginal;
        final String codigoInyectado;
        final String origen;

        Fila(long orden, double segundoReloj, Lectura l, String codigoOriginal, String origen) {
            this.orden = orden;
            this.segundoReloj = segundoReloj;
            this.lectura = l;
            this.tsMedicion = l.tsMedicion;
            this.meterId = l.meterId;
            this.transformerId = l.transformerId;
            this.codigoOriginal = codigoOriginal;
            this.codigoInyectado = l.codigoEvento;
            this.origen = origen;
        }
    }

    public static final String CABECERA =
            "orden,segundo_reloj_nominal,ts_emision_ms,ts_medicion_ms,meter_id,transformer_id,codigo_original,codigo_inyectado,origen";

    private boolean cerrado;
    public void terminar() { synchronized (filas) { cerrado = true; } }

    private final List<Fila> filas = new ArrayList<>();

    /** Anota una inyeccion. "inyectada" ya trae el codigo nuevo y la marca de emision. */
    public void anotar(double segundoReloj, Lectura inyectada, String codigoOriginal, String origen) {
        int n;
        synchronized (filas) {
            if (cerrado) return;
            filas.add(new Fila(filas.size() + 1, segundoReloj, inyectada, codigoOriginal, origen));
            n = filas.size();
        }
        if (n <= IMPRESAS) {
            System.out.printf(Locale.ROOT, "[INYECTADO] #%d t=%.1fs %s %s -> %s (%s; no es dato del dataset)%n",
                    n, segundoReloj, inyectada.meterId, codigoOriginal, inyectada.codigoEvento, origen);
        }
    }

    public int cantidad() {
        synchronized (filas) {
            return filas.size();
        }
    }

    /** Filas cuyo codigo inyectado es critico (las alertas no criticas no cuentan como "criticas inyectadas"). */
    public int cantidadCriticas(CodigosEvento tabla) {
        synchronized (filas) {
            int n = 0;
            for (Fila f : filas) if (tabla.categoriaDe(f.codigoInyectado).esCritico) n++;
            return n;
        }
    }

    /** Escribe inyecciones_&lt;idCorrida&gt;.csv y devuelve su ruta. */
    public Path escribir(Path carpeta, String idCorrida) throws IOException {
        Files.createDirectories(carpeta);
        Path archivo = carpeta.resolve("inyecciones_" + idCorrida + ".csv");
        List<Fila> copia;
        synchronized (filas) {
            copia = new ArrayList<>(filas);
        }
        try (BufferedWriter w = Files.newBufferedWriter(archivo, StandardCharsets.UTF_8)) {
            w.write(CABECERA);
            w.newLine();
            for (Fila f : copia) {
                w.write(String.format(Locale.ROOT, "%d,%.3f,%d,%d,%s,%s,%s,%s,%s", f.orden, f.segundoReloj, f.lectura.tsEmision,
                        f.tsMedicion, f.meterId, f.transformerId, f.codigoOriginal, f.codigoInyectado, f.origen));
                w.newLine();
            }
        }
        return archivo;
    }
}
