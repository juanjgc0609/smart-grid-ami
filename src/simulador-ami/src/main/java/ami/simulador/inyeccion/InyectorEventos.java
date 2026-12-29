package ami.simulador.inyeccion;

import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Inyector de eventos criticos de prueba. El dataset real casi no trae senales criticas (no tiene LAST_GASP ni
 * OVERLOAD), asi que el simulador marca algunas lecturas con un codigo critico. Tres formas:
 *   - aleatoria: cada lectura NORMAL se convierte con probabilidad "probabilidad" en un codigo critico elegido al azar
 *     de la lista (Simulador.ProbCritico y Simulador.CodigosCriticos);
 *   - programada: un archivo (Simulador.EventosProgramados) dice "en el segundo S de reloj nominal, el medidor M emite el
 *     codigo C"; sale en la primera lectura de M a partir de ese segundo.
 *   - terminal: una solicitud manual espera la proxima lectura NORMAL del dispositivo indicado.
 * Es REPRODUCIBLE: con la misma semilla y la misma secuencia de lecturas produce las mismas inyecciones.
 * Por eso hay UN inyector por emisor (cada uno con su Random): asi el orden de los hilos no cambia el resultado.
 * El candado del inyector protege tambien las solicitudes del terminal. Todo lo inyectado queda registrado.
 */
public final class InyectorEventos {
    /** Un evento del archivo de eventos programados. */
    public static final class Programado {
        public final double segundo;
        public final String meterId;
        public final String codigo;

        public Programado(double segundo, String meterId, String codigo) {
            this.segundo = segundo;
            this.meterId = meterId;
            this.codigo = codigo;
        }
    }

    private static final String NORMAL = "NORMAL";

    private final double probabilidad;
    private final List<String> codigos;
    private final Random azar;
    private final Map<String, ArrayDeque<Programado>> pendientes = new HashMap<>();
    private final Map<String, ArrayDeque<String>> terminal = new HashMap<>();
    private final java.util.Set<String> agotados = new java.util.HashSet<>();
    private int pendientesTerminal;
    private static final int MAX_PENDIENTES_TERMINAL = 1000;
    private final RegistroInyecciones registro;
    private java.util.Set<String> excluidos = java.util.Set.of();
    public synchronized void excluir(java.util.Set<String> ids) { excluidos = java.util.Set.copyOf(ids); }
    private final Map<Lectura, String> origenes = new java.util.IdentityHashMap<>();
    private final Map<Lectura, String> originales = new java.util.IdentityHashMap<>();
    public synchronized String origen(Lectura l) { originales.remove(l); String o = origenes.remove(l); return o == null ? "REAL" : o; }
    public synchronized String codigoOriginal(Lectura l) { return originales.getOrDefault(l, l.codigoEvento); }

    /** Quita los metadatos de una lectura inyectada que ya no los necesita (las no criticas no pasan por origen()). */
    public synchronized void olvidar(Lectura l) { origenes.remove(l); originales.remove(l); }

    /** Cantidad de lecturas con metadatos aun sin consumir; solo para pruebas. */
    synchronized int metadatosPendientes() { return origenes.size() + originales.size(); }

    /**
     * Un codigo es inyectable si la tabla lo conoce y no es NORMAL: criticos (LAST_GASP, TAMPER...) y alertas
     * (VOLTAGE_SAG, OVERLOAD). Lo usan la consola de campo y los eventos programados; el sorteo aleatorio sigue
     * usando solo los criticos de Simulador.CodigosCriticos.
     */
    public static boolean inyectable(CodigosEvento tabla, String codigo) {
        CodigosEvento.Categoria c = tabla.categoriaDe(codigo);
        return c != CodigosEvento.Categoria.NORMAL && c != CodigosEvento.Categoria.DESCONOCIDO;
    }

    /** Solo encola; la lectura y el envio siguen siendo responsabilidad del emisor. */
    public synchronized void solicitarTerminal(String meterId, String codigo) {
        if (agotados.contains(meterId)) throw new IllegalArgumentException("Dispositivo sin mas lecturas: " + meterId);
        if (pendientesTerminal >= MAX_PENDIENTES_TERMINAL)
            throw new IllegalArgumentException("Cola del terminal llena; espere a que se emitan las solicitudes.");
        terminal.computeIfAbsent(meterId, k -> new ArrayDeque<>()).add(codigo);
        pendientesTerminal++;
    }

    public synchronized int pendientesTerminal() { return pendientesTerminal; }

    /** No se promete una inyeccion cuando la fuente ya termino. */
    public synchronized void agotar(String meterId) {
        agotados.add(meterId);
        ArrayDeque<String> cola = terminal.remove(meterId);
        if (cola != null) {
            pendientesTerminal -= cola.size();
            System.err.println("[campo] " + cola.size() + " solicitudes sin inyectar: fin de lecturas de " + meterId);
        }
    }


    /**
     * @param probabilidad probabilidad por lectura NORMAL (0 = no inyectar al azar)
     * @param codigos      codigos criticos entre los que se elige (no vacia si probabilidad &gt; 0)
     * @param semilla      semilla del Random de este inyector
     * @param programados  eventos programados (puede estar vacia; solo se usan los de los medidores que pasen por aqui)
     */
    public InyectorEventos(double probabilidad, List<String> codigos, long semilla, List<Programado> programados,
                           RegistroInyecciones registro) {
        this.probabilidad = probabilidad;
        this.codigos = codigos;
        this.azar = new Random(semilla);
        this.registro = registro;
        List<Programado> ordenados = new ArrayList<>(programados);
        ordenados.sort(Comparator.comparingDouble(p -> p.segundo));
        for (Programado p : ordenados) {
            pendientes.computeIfAbsent(p.meterId, k -> new ArrayDeque<>()).add(p);
        }
    }

    /**
     * Devuelve la lectura tal cual o una copia con el codigo critico. El emisor fijara tsEmision al enviar.
     * @param segundoReloj segundos de reloj nominales (avanzan por tick, independientes del atraso)
     */
    public synchronized Lectura aplicar(Lectura l, double segundoReloj) {
        // Una peticion explicita tambien puede apuntar al macro. No pisa eventos reales.
        ArrayDeque<String> manuales = terminal.get(l.meterId);
        if (NORMAL.equals(l.codigoEvento) && manuales != null && !manuales.isEmpty()) {
            String codigo = manuales.remove();
            if (manuales.isEmpty()) terminal.remove(l.meterId);
            pendientesTerminal--;
            return inyectar(l, codigo, segundoReloj, "TERMINAL");
        }
        if (excluidos.contains(l.meterId) || !NORMAL.equals(l.codigoEvento)) return l;
        double sorteo = probabilidad > 0 ? azar.nextDouble() : 1.0;     // siempre se consume un sorteo (reproducible)
        ArrayDeque<Programado> cola = pendientes.get(l.meterId);
        if (cola != null && !cola.isEmpty() && cola.peek().segundo <= segundoReloj) {
            return inyectar(l, cola.poll().codigo, segundoReloj, "PROGRAMADO");
        }
        if (sorteo < probabilidad && NORMAL.equals(l.codigoEvento)) {   // no se pisan los eventos reales del dataset
            String codigo = codigos.get(azar.nextInt(codigos.size()));
            return inyectar(l, codigo, segundoReloj, "ALEATORIO");
        }
        return l;
    }

    private Lectura inyectar(Lectura l, String codigo, double segundoReloj, String origen) {
        Lectura nueva = new Lectura(l.meterId, l.transformerId, l.tsMedicion, l.voltajeRms, l.potenciaActivaKw,
                l.energiaAcumuladaKwh, codigo, l.tsEmision);
        origenes.put(nueva, "INYECTADO_" + origen);
        originales.put(nueva, l.codigoEvento);
        // Se cuenta al inyectar: si el tick se aborta antes del envio, no figura entre las criticas enviadas.
        registro.anotar(segundoReloj, nueva, l.codigoEvento, origen);
        return nueva;
    }

    /**
     * Lee el archivo de eventos programados: CSV con cabecera "segundo,meter_id,codigo_evento".
     * Formato definido por el simulador (la especificacion no lo fija). Lineas vacias o con # se ignoran.
     */
    public static List<Programado> leerProgramados(Path archivo) throws IOException {
        List<Programado> lista = new ArrayList<>();
        List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
        if (lineas.isEmpty() || !lineas.get(0).trim().equals("segundo,meter_id,codigo_evento"))
            throw new IOException(archivo + ": cabecera esperada segundo,meter_id,codigo_evento");
        for (int i = 1; i < lineas.size(); i++) {           // la linea 0 es la cabecera
            String linea = lineas.get(i).trim();
            if (linea.isEmpty() || linea.startsWith("#")) {
                continue;
            }
            String[] c = linea.split(",", -1);
            if (c.length != 3) {
                throw new IOException(archivo + ", linea " + (i + 1)
                        + ": se esperaban 3 columnas segundo,meter_id,codigo_evento");
            }
            try {
                double segundo = Double.parseDouble(c[0].trim());
                if (!Double.isFinite(segundo) || segundo < 0) throw new NumberFormatException();
                lista.add(new Programado(segundo, c[1].trim(), c[2].trim()));
            } catch (NumberFormatException e) {
                throw new IOException(archivo + ", linea " + (i + 1) + ": segundo invalido '" + c[0] + "'");
            }
        }
        return lista;
    }
}
