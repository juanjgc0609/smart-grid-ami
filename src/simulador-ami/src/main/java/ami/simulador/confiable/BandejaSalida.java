package ami.simulador.confiable;

import SmartGrid.Lectura;
import SmartGrid.SenalCritica;
import ami.comun.persistencia.SerializadorLectura;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Reliable Messaging: PersistentStore del emisor (bandeja de salida en disco).
 * Carpeta &lt;base&gt;/&lt;idCorrida&gt;/ con un archivo &lt;idMensaje&gt;.msg por cada senal critica que aun no ha sido
 * confirmada. Una senal se guarda ANTES de enviarla y se borra solo cuando llega su confirmacion; si el simulador
 * cae, al volver con el mismo idCorrida lo que quedo en la carpeta se reenvia. Junto a la senal se guardan el
 * codigo original y el origen de la inyeccion (solo sirven para el CSV de resultados).
 *
 * Tambien guarda en secuencias.properties el ultimo seq asignado a cada medidor. Hace falta porque las senales
 * confirmadas se borran: sin ese archivo, un reinicio volveria a usar el seq 1 y el receptor tomaria una critica
 * NUEVA por una repetida (mismo idMensaje) y la descartaria. Si ese archivo se pierde, los seq se recalculan solo
 * desde los .msg que sigan en disco: NO cubre las senales ya confirmadas y borradas, asi que un seq podria
 * reutilizarse.
 *
 * Escritura segura: se escribe un archivo temporal y se mueve al nombre final (atomico si el sistema de archivos
 * lo permite), asi nunca queda un .msg a medio escribir. Seguro entre hilos: dos candados, uno para el mapa de
 * seq y otro para el archivo de secuencias (con numero de version para que nunca quede en disco un seq menor
 * que uno ya asignado). Cada .msg tiene nombre propio, por eso guardar/borrar no necesitan candado.
 */
public final class BandejaSalida {
    private static final String EXTENSION = ".msg";
    private static final String ARCHIVO_SECUENCIAS = "secuencias.properties";

    /** Una senal leida del disco con los datos para el CSV. */
    public record Guardada(SenalCritica senal, String codigoOriginal, String origen) { }

    private final Path carpeta;
    private final Object candadoSeq = new Object();       // protege ultimoSeq y version
    private final Object candadoDisco = new Object();     // protege la escritura de secuencias.properties
    private final Map<String, Long> ultimoSeq = new HashMap<>();   // origenId -> ultimo seq asignado
    private long version;                                 // se incrementa en cada seq asignado
    private long versionEscrita;                          // version de lo ultimo escrito en disco

    /** Crea (si hace falta) la carpeta &lt;base&gt;/&lt;idCorrida&gt; y carga las secuencias guardadas. */
    public BandejaSalida(Path base, String idCorrida) throws IOException {
        this.carpeta = base.resolve(idCorrida);
        Files.createDirectories(carpeta);
        Path archivo = carpeta.resolve(ARCHIVO_SECUENCIAS);
        if (Files.isRegularFile(archivo)) {
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(archivo)) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                System.err.println("[bandeja] no se pudo leer " + archivo + ": " + e + " (se recalcula desde los .msg)");
            }
            for (String clave : p.stringPropertyNames()) {
                try { ultimoSeq.put(clave, Long.parseLong(p.getProperty(clave).trim())); }
                catch (NumberFormatException e) { System.err.println("[bandeja] seq invalido para " + clave + " en " + archivo); }
            }
        }
    }

    public Path carpeta() { return carpeta; }

    /**
     * Asigna el siguiente seq del medidor (empieza en 1) y lo deja guardado en disco antes de devolverlo.
     * Si el disco falla avisa por stderr y sigue con el seq en memoria (se pierde la proteccion ante reinicios).
     */
    public long siguienteSeq(String origenId) {
        long siguiente;
        long miVersion;
        Properties copia = new Properties();
        synchronized (candadoSeq) {
            siguiente = ultimoSeq.getOrDefault(origenId, 0L) + 1;
            ultimoSeq.put(origenId, siguiente);
            miVersion = ++version;
            ultimoSeq.forEach((k, v) -> copia.setProperty(k, Long.toString(v)));
        }
        synchronized (candadoDisco) {                     // la E/S no ocupa el candado del mapa
            if (miVersion > versionEscrita) {             // una copia mas nueva ya se escribio: esta no se escribe
                try {
                    escribirSecuencias(copia);
                    versionEscrita = miVersion;
                } catch (IOException e) {
                    System.err.println("[bandeja] no se pudo guardar las secuencias en " + carpeta + ": " + e);
                }
            }
        }
        return siguiente;
    }

    /**
     * Guarda la senal en &lt;idMensaje&gt;.msg (temporal + mover) junto con el codigo original y el origen de la
     * inyeccion. Lanza IOException o IllegalArgumentException si no puede.
     */
    public void guardar(SenalCritica s, String codigoOriginal, String origen) throws IOException {
        validarNombre(s.idMensaje);
        String texto = "idMensaje=" + s.idMensaje + "\n"
                + "origenId=" + s.origenId + "\n"
                + "seq=" + s.seq + "\n"
                + "codigoOriginal=" + codigoOriginal + "\n"
                + "origen=" + origen + "\n"
                + "lectura=" + SerializadorLectura.serializar(s.lectura) + "\n";
        escribirSeguro(carpeta.resolve(s.idMensaje + EXTENSION), texto.getBytes(StandardCharsets.UTF_8));
    }

    /** Borra el archivo de la senal confirmada (si no existe, no pasa nada). */
    public void borrar(String idMensaje) throws IOException {
        validarNombre(idMensaje);
        Files.deleteIfExists(carpeta.resolve(idMensaje + EXTENSION));
    }

    /**
     * Lee todas las senales que quedaron en disco (arranque). Un archivo ilegible se avisa por stderr y se salta:
     * no tumba el arranque. Borra los .tmp huerfanos (escrituras interrumpidas) y sube las secuencias si algun
     * .msg trae un seq mayor que el guardado.
     */
    public List<Guardada> cargarTodas() {
        List<Guardada> senales = new ArrayList<>();
        List<Path> archivos;
        try (Stream<Path> lista = Files.list(carpeta)) {
            archivos = lista.sorted().toList();
        } catch (IOException e) {
            System.err.println("[bandeja] no se pudo listar " + carpeta + ": " + e);
            return senales;
        }
        for (Path archivo : archivos) {
            String nombre = archivo.getFileName().toString();
            if (nombre.endsWith(".tmp")) {
                try { Files.deleteIfExists(archivo); }
                catch (IOException e) { System.err.println("[bandeja] no se pudo borrar el temporal " + archivo + ": " + e); }
            } else if (nombre.endsWith(EXTENSION)) {
                try {
                    Guardada g = leer(archivo);
                    senales.add(g);
                    synchronized (candadoSeq) { ultimoSeq.merge(g.senal().origenId, g.senal().seq, Math::max); }
                } catch (Exception e) {
                    System.err.println("[bandeja] archivo corrupto, se salta: " + archivo + " (" + e + ")");
                }
            }
        }
        return senales;
    }

    private static Guardada leer(Path archivo) throws IOException {
        String idMensaje = null, origenId = null, seq = null, lectura = null, original = null, origen = null;
        for (String linea : Files.readAllLines(archivo, StandardCharsets.UTF_8)) {
            int i = linea.indexOf('=');
            if (i < 0) continue;
            String valor = linea.substring(i + 1);
            switch (linea.substring(0, i)) {
                case "idMensaje" -> idMensaje = valor;
                case "origenId" -> origenId = valor;
                case "seq" -> seq = valor;
                case "lectura" -> lectura = valor;
                case "codigoOriginal" -> original = valor;
                case "origen" -> origen = valor;
                default -> { }
            }
        }
        if (idMensaje == null || origenId == null || seq == null || lectura == null) {
            throw new IllegalArgumentException("faltan campos");
        }
        if (!archivo.getFileName().toString().equals(idMensaje + EXTENSION)) {
            throw new IllegalArgumentException("el nombre no coincide con idMensaje");
        }
        Lectura l = SerializadorLectura.deserializar(lectura);
        SenalCritica s = new SenalCritica(idMensaje, origenId, Long.parseLong(seq), l);
        return new Guardada(s, original == null ? l.codigoEvento : original, origen == null ? "REAL" : origen);
    }

    private void escribirSecuencias(Properties p) throws IOException {
        Path temporal = carpeta.resolve(ARCHIVO_SECUENCIAS + ".tmp");
        try (OutputStream out = Files.newOutputStream(temporal)) {
            p.store(out, "ultimo seq asignado por medidor");
        }
        mover(temporal, carpeta.resolve(ARCHIVO_SECUENCIAS));
    }

    private void escribirSeguro(Path destino, byte[] contenido) throws IOException {
        Path temporal = destino.resolveSibling(destino.getFileName() + ".tmp");
        Files.write(temporal, contenido, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        mover(temporal, destino);
    }

    /** Mover atomico; si el sistema de archivos no lo soporta, mover reemplazando. */
    private static void mover(Path temporal, Path destino) throws IOException {
        try {
            Files.move(temporal, destino, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporal, destino, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** El idMensaje es el nombre del archivo: solo letras, numeros, punto, guion y guion bajo. */
    private static void validarNombre(String idMensaje) {
        if (idMensaje == null || !idMensaje.matches("[a-zA-Z0-9._-]+")) {
            throw new IllegalArgumentException("idMensaje no sirve como nombre de archivo: " + idMensaje);
        }
    }
}
