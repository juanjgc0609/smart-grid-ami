package ami.simulador;

import ami.comun.dominio.MapaTopologia;
import ami.comun.eventos.CodigosEvento;
import ami.comun.util.Tiempo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;

/**
 * Todas las propiedades del simulador, con su valor por defecto y su validacion.
 * Se construye desde un Map de propiedades (las del archivo .cfg). Si hay valores invalidos lanza
 * IllegalArgumentException con TODOS los problemas, uno por linea, nombrando la propiedad.
 */
public final class ConfigSimulador {
    public enum Modo { REPLAY, SINTETICO }

    public enum Destino { MONOLITO, DISTRIBUIDA }

    /** El dataset real es de 2025: el replay no admite otras fechas. */
    private static final long INICIO_2025 = Tiempo.epochMs(2025, 1, 1, 0, 0, 0);
    private static final long INICIO_2026 = Tiempo.epochMs(2026, 1, 1, 0, 0, 0);

    public final Modo modo;
    public final Destino destino;
    public final double factor;
    public final String transformadores;          // "todos", "N" o "T-101,T-102"
    public final long desdeMs;
    public final long hastaMs;
    public final int loteTamano;
    public final PerfilCarga perfil;              // siempre presente (constante si no hay PerfilCarga)
    public final double duracionSeg;              // 0 = sin limite de reloj
    public final double probCritico;
    public final Path eventosProgramados;         // null si no hay
    public final List<String> codigosCriticos;
    public final long semilla;
    public final String idCorrida;
    public final int hilos; // 0: un hilo por transformador seleccionado
    public final boolean desfase;
    public final double relocalizarSeg;
    public final Path datasetCarpeta;
    public final Path indiceCarpeta;
    public final String ingestaProxy;
    public final String registroProxy;
    public final double corteSeg;
    public final double corteInicioSeg;
    public final double perdida;
    public final double perderAck;
    public final int reintentoMs;          // cada cuanto se reintentan las criticas sin confirmar
    public final int loteConfiable;        // maximo de senales criticas por llamada entregar
    public final Path outbox;              // carpeta base de la bandeja de salida (se usa <outbox>/<idCorrida>/)
    public final int cierreConfiableMs;    // espera maxima al cerrar para vaciar las criticas pendientes
    public final Path resultadosCarpeta;
    public final boolean terminal; // consola de inyeccion manual por entrada estandar
    public final int terminalesCampo;       // Terminales Portatiles de Campo (TP-<transformador>), 0 = ninguno
    public final int terminalCadenciaTicks; // el TP emite cuando tick % cadencia == 0

    private ConfigSimulador(Lector l) {
        modo = l.enumerado("Simulador.Modo", Modo.REPLAY, Modo.values());
        destino = l.enumerado("Simulador.Destino", Destino.MONOLITO, Destino.values());
        factor = l.decimal("Simulador.Factor", 1.0, PerfilCarga.FACTOR_MINIMO, PerfilCarga.FACTOR_MAXIMO);
        transformadores = l.texto("Simulador.Transformadores", "todos");
        long d = l.fecha("Simulador.Desde", INICIO_2025);
        desdeMs = d;
        hastaMs = l.fecha("Simulador.Hasta", d + 24L * 3_600_000L);
        loteTamano = l.entero("Simulador.LoteTamano", 100, 1, 100_000);
        String textoPerfil = l.texto("Simulador.PerfilCarga", "");
        perfil = l.perfil(textoPerfil, factor);
        duracionSeg = l.decimal("Simulador.DuracionSeg", 0.0, 0.0, Double.MAX_VALUE);
        probCritico = l.decimal("Simulador.ProbCritico", 0.0, 0.0, 1.0);
        String ev = l.texto("Simulador.EventosProgramados", "");
        eventosProgramados = ev.isEmpty() ? null : Paths.get(ev);
        codigosCriticos = l.lista("Simulador.CodigosCriticos",
                "LAST_GASP");     // un LAST_GASP afecta el estado de todo el transformador
        semilla = l.largo("Simulador.Semilla", 42L);
        idCorrida = l.texto("Simulador.IdCorrida", "corrida-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                .format(LocalDateTime.now()));
        hilos = l.entero("Simulador.Hilos", 0, 0, 1000);
        desfase = l.booleano("Simulador.Desfase", true);
        relocalizarSeg = l.decimal("Simulador.RelocalizarSeg", 10, 0.001, 1e9);
        datasetCarpeta = Paths.get(l.texto("Dataset.Carpeta", "datos-muestra"));
        indiceCarpeta = Paths.get(l.texto("Indice.Carpeta", "indice"));
        ingestaProxy = l.texto("Ingesta.Proxy", "");
        registroProxy = l.texto("Registro.Proxy", "");
        corteSeg = l.decimal("Fallos.CorteSeg", 0.0, 0.0, Double.MAX_VALUE);
        corteInicioSeg = l.decimal("Fallos.CorteInicioSeg", 0.0, 0.0, Double.MAX_VALUE);
        perdida = l.decimal("Fallos.Perdida", 0.0, 0.0, 1.0);
        perderAck = l.decimal("Fallos.PerderAck", 0.0, 0.0, 1.0);
        // Reliable Messaging (solo destino distribuida). Valores por defecto NO confirmados por el equipo.
        reintentoMs = l.entero("Simulador.ReintentoMs", 1000, 1, 3_600_000);
        loteConfiable = l.entero("Simulador.LoteConfiable", 50, 1, 100_000);
        outbox = Paths.get(l.texto("Simulador.Outbox", "outbox"));
        cierreConfiableMs = l.entero("Simulador.CierreConfiableMs", 5000, 0, 600_000);
        resultadosCarpeta = Paths.get(l.texto("Resultados.Carpeta", "resultados"));
        terminal = l.booleano("Simulador.Terminal", false);
        terminalesCampo = l.entero("Simulador.TerminalesCampo", 0, 0, 100_000);
        terminalCadenciaTicks = l.entero("Simulador.TerminalCadenciaTicks", 10, 1, 1_000_000);

        int mensajeKb = l.entero("Ice.MessageSizeMax", 4096, 1, Integer.MAX_VALUE);
        // Presupuesto conservador; un unico mecanismo limita la cantidad de lecturas por lote.
        if (loteTamano > Math.max(1, ((long) mensajeKb * 1024 - 512) / 256))
            l.error("Simulador.LoteTamano excede el presupuesto de Ice.MessageSizeMax=" + mensajeKb);
        if (loteConfiable > Math.max(1, ((long) mensajeKb * 1024 - 512) / 256))
            l.error("Simulador.LoteConfiable excede el presupuesto de Ice.MessageSizeMax=" + mensajeKb);
        if (eventosProgramados != null && !Files.isRegularFile(eventosProgramados))
            l.error("Simulador.EventosProgramados: archivo inexistente: " + eventosProgramados);
        java.util.Properties eventos = new java.util.Properties();
        l.props.forEach((k,v) -> { if (k.startsWith("Eventos.")) eventos.setProperty(k,v); });
        CodigosEvento tabla = new CodigosEvento(eventos);
        for (String codigo : codigosCriticos) if (!tabla.categoriaDe(codigo).esCritico)
            l.error("Simulador.CodigosCriticos: codigo no critico o desconocido: " + codigo);
        if (idCorrida.length() > 128 || !idCorrida.matches("[a-zA-Z0-9._-]+")) l.error("Simulador.IdCorrida: maximo 128 caracteres: letras, numeros, punto, guion o guion bajo");
        // ---- validaciones que cruzan propiedades ----
        if (desdeMs >= hastaMs) {
            l.error("Simulador.Desde debe ser anterior a Simulador.Hasta");
        }
        if (modo == Modo.REPLAY && (desdeMs < INICIO_2025 || hastaMs > INICIO_2026)) {
            l.error("En modo replay Simulador.Desde y Simulador.Hasta deben estar dentro de 2025 (el anio del dataset)");
        }
        String t = transformadores.trim();
        if (!t.equalsIgnoreCase("todos") && !t.matches("\\d+")) {
            for (String id : t.split(",", -1)) {
                if (id.trim().isEmpty()) {
                    l.error("Simulador.Transformadores: use 'todos', un numero N o una lista 'T-101,T-102' (recibido '"
                            + transformadores + "')");
                    break;
                }
            }
        } else if (t.matches("\\d+") && !numeroTransformadoresValido(t)) {
            l.error("Simulador.Transformadores: N debe ser un entero entre 1 y " + Long.MAX_VALUE);
        }
        if (destino == Destino.MONOLITO && ingestaProxy.isEmpty()) {
            l.error("Ingesta.Proxy es obligatorio cuando Simulador.Destino=monolito (ej. Ingesta:tcp -h 127.0.0.1 -p 11000)");
        }
        if (destino == Destino.DISTRIBUIDA && registroProxy.isEmpty()) {
            l.error("Registro.Proxy es obligatorio cuando Simulador.Destino=distribuida (ej. RegistroServicios:tcp -h 127.0.0.1 -p 10000)");
        }
        for (String clave : l.props.keySet()) if (!l.leidas.contains(clave)
                && !clave.startsWith("Ice.") && !clave.startsWith("Eventos."))
            l.error("Propiedad desconocida: " + clave + ". Claves validas: " + new java.util.TreeSet<>(l.leidas));
        l.lanzarSiHayErrores();
    }

    private static boolean numeroTransformadoresValido(String t) {
        try { return Long.parseLong(t) > 0; } catch (NumberFormatException e) { return false; }
    }

    /** Construye y valida la configuracion; las propiedades que falten toman su valor por defecto. */
    public static ConfigSimulador desde(Map<String, String> propiedades) {
        return new ConfigSimulador(new Lector(propiedades));
    }

    /** Transformadores a simular, segun Simulador.Transformadores, validados contra la topologia. */
    public List<String> seleccionar(MapaTopologia mapa) {
        List<String> todos = mapa.transformadores();
        String t = transformadores.trim();
        if (t.equalsIgnoreCase("todos")) {
            return todos;
        }
        if (t.matches("\\d+")) {
            long n = Long.parseLong(t);
            if (n > todos.size()) {
                throw new IllegalArgumentException("Simulador.Transformadores=" + n + " pero la topologia solo tiene "
                        + todos.size() + " transformadores");
            }
            return new ArrayList<>(todos.subList(0, (int) n));
        }
        List<String> elegidos = new ArrayList<>();
        List<String> desconocidos = new ArrayList<>();
        for (String id : t.split(",")) {
            String limpio = id.trim();
            if (mapa.existeTransformador(limpio)) {
                elegidos.add(limpio);
            } else {
                desconocidos.add(limpio);
            }
        }
        if (!desconocidos.isEmpty()) {
            throw new IllegalArgumentException("Simulador.Transformadores: no existen en la topologia: " + desconocidos);
        }
        return elegidos;
    }

    /** Lector de propiedades que va acumulando los errores. */
    private static final class Lector {
        private final Map<String, String> props;
        private final Set<String> leidas = new HashSet<>();
        private final List<String> errores = new ArrayList<>();

        Lector(Map<String, String> props) {
            this.props = props;
        }

        void error(String mensaje) {
            errores.add(mensaje);
        }

        void lanzarSiHayErrores() {
            if (!errores.isEmpty()) {
                throw new IllegalArgumentException("Configuracion del simulador invalida:\n  - "
                        + String.join("\n  - ", errores));
            }
        }

        String texto(String clave, String defecto) {
            leidas.add(clave);
            String v = props.get(clave);
            return v == null || v.trim().isEmpty() ? defecto : v.trim();
        }

        double decimal(String clave, double defecto, double min, double max) {
            leidas.add(clave);
            String v = props.get(clave);
            if (v == null || v.trim().isEmpty()) {
                return defecto;
            }
            try {
                double d = Double.parseDouble(v.trim());
                if (!Double.isFinite(d) || d < min || d > max) {
                    error(clave + " debe estar entre " + min + " y " + max + " (valor: '" + v.trim() + "')");
                    return defecto;
                }
                return d;
            } catch (NumberFormatException e) {
                error(clave + " debe ser un numero (valor: '" + v.trim() + "')");
                return defecto;
            }
        }

        int entero(String clave, int defecto, int min, int max) {
            leidas.add(clave);
            String v = props.get(clave);
            if (v == null || v.trim().isEmpty()) {
                return defecto;
            }
            try {
                int n = Integer.parseInt(v.trim());
                if (n < min || n > max) {
                    error(clave + " debe estar entre " + min + " y " + max + " (valor: '" + v.trim() + "')");
                    return defecto;
                }
                return n;
            } catch (NumberFormatException e) {
                error(clave + " debe ser un entero (valor: '" + v.trim() + "')");
                return defecto;
            }
        }

        long largo(String clave, long defecto) {
            leidas.add(clave);
            String v = props.get(clave);
            if (v == null || v.trim().isEmpty()) {
                return defecto;
            }
            try {
                return Long.parseLong(v.trim());
            } catch (NumberFormatException e) {
                error(clave + " debe ser un entero (valor: '" + v.trim() + "')");
                return defecto;
            }
        }

        boolean booleano(String clave, boolean defecto) {
            String v = texto(clave, "");
            if (v.isEmpty()) {
                return defecto;
            }
            if (v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) {
                return Boolean.parseBoolean(v);
            }
            error(clave + " debe ser true o false (valor: '" + v + "')");
            return defecto;
        }

        <E extends Enum<E>> E enumerado(String clave, E defecto, E[] valores) {
            String v = texto(clave, "");
            if (v.isEmpty()) {
                return defecto;
            }
            for (E e : valores) {
                if (e.name().equalsIgnoreCase(v)) {
                    return e;
                }
            }
            error(clave + " debe ser uno de " + Arrays.toString(valores).toLowerCase() + " (valor: '" + v + "')");
            return defecto;
        }

        /** Acepta yyyy-MM-dd (00:00:00) o yyyy-MM-dd HH:mm:ss, siempre en UTC. */
        long fecha(String clave, long defecto) {
            String v = texto(clave, "");
            if (v.isEmpty()) {
                return defecto;
            }
            try {
                return Tiempo.epochMs(v.length() == 10 ? v + " 00:00:00" : v);
            } catch (IllegalArgumentException e) {
                error(clave + " debe ser yyyy-MM-dd o yyyy-MM-dd HH:mm:ss (valor: '" + v + "')");
                return defecto;
            }
        }

        List<String> lista(String clave, String defecto) {
            List<String> r = new ArrayList<>();
            for (String s : texto(clave, defecto).split(",")) {
                if (!s.trim().isEmpty()) {
                    r.add(s.trim());
                }
            }
            if (r.isEmpty()) {
                error(clave + " no puede quedar vacia");
            }
            return r;
        }

        PerfilCarga perfil(String texto, double factor) {
            if (texto.isEmpty()) {
                return PerfilCarga.constante(factor);
            }
            try {
                return PerfilCarga.parsear(texto);
            } catch (IllegalArgumentException e) {
                error("Simulador.PerfilCarga: " + e.getMessage());
                return PerfilCarga.constante(factor);
            }
        }
    }
}
