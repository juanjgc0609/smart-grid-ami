package ami.simulador;

import ami.comun.dataset.ConstructorIndice;
import ami.comun.muestra.GeneradorMuestra;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Muestra pequena (2 circuitos x 2 transformadores x 8 medidores, 2 dias desde 2025-01-31, cruza el cambio de mes)
 * generada con GeneradorMuestra y ConstructorIndice de :comun en una carpeta temporal. Se crea una sola vez por JVM de
 * pruebas y se borra al salir; asi las pruebas no dependen de datos-muestra/ (que no esta versionada).
 */
final class MuestraM1 {
    static final Path CARPETA;
    static final Path INDICE;
    static final Path CSV;

    static {
        try {
            CARPETA = Files.createTempDirectory("muestra-m1-");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> borrar(CARPETA)));
            GeneradorMuestra.generar(CARPETA, new GeneradorMuestra.Parametros());   // valores por defecto
            CSV = CARPETA.resolve("telemetria_ami_piloto.csv");
            INDICE = CARPETA.resolve("indice");
            new ConstructorIndice(CSV, INDICE).construir();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private MuestraM1() { }

    /** Ya no salta: la muestra se genera sola. Se conserva para no tocar los llamadores. */
    static void requerir() { }

    private static void borrar(Path raiz) {
        try (Stream<Path> s = Files.walk(raiz)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignorada) {
            // limpieza de mejor esfuerzo
        }
    }
}
