package ami.monolito;

import SmartGrid.ErrorAmi;
import SmartGrid.Topologia;
import ami.comun.analitica.ConfigAnalitica;
import ami.comun.analitica.MetodoEnergia;
import ami.comun.consulta.CalculadorIndices;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dominio.MapaTopologia;
import ami.comun.estado.EntregadorSincrono;
import ami.comun.estado.TableroEstado;
import ami.comun.eventos.CategorizadorEventos;
import ami.comun.eventos.CodigosEvento;
import ami.comun.eventos.ExtractorCampos;
import ami.comun.eventos.PriorizadorEventos;
import ami.comun.eventos.ReglasEstado;
import ami.comun.persistencia.ConexionBD;
import ami.comun.persistencia.RepositorioDatos;
import ami.comun.persistencia.RepositorioJdbc;
import ami.comun.persistencia.RepositorioMemoria;
import ami.comun.seguridad.ControlAcceso;
import ami.comun.seguridad.GestorSesiones;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;

/**
 * Monolito (linea base): UN proceso, UN adaptador ICE ("Monolito") que publica todos los servants.
 * Identidad de cada objeto = nombre de su interfaz. Todo se ejecuta en el mismo proceso y de forma sincrona,
 * sin colas ni distribucion. Se configura con un .cfg (ver config/monolito.cfg).
 */
public class ServidorMonolito implements AutoCloseable {

    private static final String[] PREFIJOS = {"Ice", "Monolito", "Ami", "Bd", "Eventos"};

    // Propiedades Ami.* y Bd.* que el monolito lee; cualquier otra con esos prefijos es un error de digitacion
    private static final Set<String> PROPIEDADES_CONOCIDAS = Set.of(
            "Ami.Repositorio", "Ami.Dataset", "Ami.Indice", "Ami.MetodoEnergia", "Ami.UmbralAltoRiesgoPct",
            "Ami.MesesConsecutivosCritico", "Ami.TimeoutObservadorMs", "Ami.VentanaNormalizacionMs",
            "Ami.SesionMinutos", "Ami.ToleranciaKwh", "Ami.CorridaPublicada", "Ami.ResumenSeg", "Ami.ResultadosCarpeta", "Bd.Url", "Bd.Usuario", "Bd.Grupo");

    private final Communicator com;
    private final ObjectAdapter adaptador;
    private final RepositorioDatos repositorio;
    private final IngestaMonolito ingesta;
    private final TableroEstado tablero;
    private boolean cerrado = false;     // protegido por this (ver close)

    /** Arranque normal: el repositorio se crea segun Ami.Repositorio (jdbc o memoria). */
    public ServidorMonolito(Properties props) {
        this(props, crearRepositorio(props));
    }

    /** Arranque con un repositorio ya creado (lo usan las pruebas para inspeccionar lo guardado). */
    public ServidorMonolito(Properties props, RepositorioDatos repositorio) {
        this.repositorio = repositorio;
        Communicator creado = null;
        try {
            MapaTopologia mapa = new MapaTopologia(leerTopologia(repositorio));
            InitializationData datos = new InitializationData();
            datos.properties = props;
            creado = Util.initialize(datos);
            this.com = creado;
            // --- piezas de dominio (todas viven en comun) ---
            CodigosEvento codigos = new CodigosEvento(propiedadesEventos(props));
            long ventanaMs = props.getPropertyAsIntWithDefault("Ami.VentanaNormalizacionMs", 300_000);
            int timeoutMs = props.getPropertyAsIntWithDefault("Ami.TimeoutObservadorMs", 2000);
            TableroEstado tablero = new TableroEstado(new EntregadorSincrono(timeoutMs));  // Observer, entrega sincrona
            this.tablero = tablero;
            tablero.inicializar(TableroEstado.estadosIniciales(mapa));
            ReglasEstado reglas = new ReglasEstado(mapa, codigos, ventanaMs);
            try {                                                  // tolerancia a fallos: recupera el ultimo estado guardado
                SmartGrid.EstadoTransformador[] guardados = repositorio.obtenerEstados();
                reglas.cargar(guardados);                          // las reglas parten del mismo estado que el tablero
                int n = tablero.restaurar(guardados);
                if (n > 0) System.out.println("[monolito] estado recuperado: " + n + " transformadores");
            } catch (ErrorAmi e) {
                System.err.println("[monolito] no se pudo recuperar el estado; se arranca desde la topologia: " + e.razon);
            }
            long sesionMs = props.getPropertyAsIntWithDefault("Ami.SesionMinutos", 30) * 60_000L;
            GestorSesiones sesiones = new GestorSesiones(repositorio, sesionMs, System::currentTimeMillis);
            ControlAcceso control = new ControlAcceso(sesiones);
            ConfigAnalitica config = configAnalitica(props);
            Path dataset = Paths.get(props.getPropertyWithDefault("Ami.Dataset", "datos-muestra/m1"));
            Path indice = Paths.get(props.getPropertyWithDefault("Ami.Indice", dataset.resolve("indice").toString()));

            // --- servants ---
            this.ingesta = new IngestaMonolito(new ExtractorCampos(), new CategorizadorEventos(codigos),
                    new PriorizadorEventos(codigos), repositorio, reglas, tablero);
            this.adaptador = com.createObjectAdapter("Monolito");        // endpoints: Monolito.Endpoints
            adaptador.add(ingesta, Util.stringToIdentity("Ingesta"));
            adaptador.add(new EstadoRedMonolito(tablero, control), Util.stringToIdentity("ServicioEstadoRed"));
            double toleranciaKwh = Double.parseDouble(props.getPropertyWithDefault("Ami.ToleranciaKwh", "1.0"));
            adaptador.add(new AnaliticaMonolito(control, repositorio, mapa, config, dataset, indice, toleranciaKwh),
                    Util.stringToIdentity("ServicioAnalitica"));
            adaptador.add(new SesionMonolito(sesiones), Util.stringToIdentity("GestorSesion"));
            // R14: consulta externa, sincrona y en el mismo proceso (sin Proxy ni RealSubject separados)
            CalculadorIndices indices = new CalculadorIndices(repositorio, mapa,
                    props.getProperty("Ami.CorridaPublicada"));
            adaptador.add(new ConsultaExternaMonolito(control, indices), Util.stringToIdentity("ConsultaExterna"));
            adaptador.add(new ReportesMonolito(repositorio, ingesta), Util.stringToIdentity("GestorReportesCampo"));
            adaptador.activate();
        } catch (RuntimeException e) {
            // arranque fallido (p. ej. puerto ocupado): no deja ni el communicator ni las conexiones abiertas
            if (creado != null) {
                creado.destroy();
            }
            repositorio.cerrar();
            throw e;
        }
    }

    /** Proxy de un servant del monolito (por su identidad), con el puerto real en que quedo escuchando. */
    public ObjectPrx proxy(String identidad) {
        return adaptador.createProxy(Util.stringToIdentity(identidad));
    }

    public IngestaMonolito ingesta() {
        return ingesta;
    }

    /** Cuantos observadores siguen suscritos (los que fallan o se demoran mas que el timeout se retiran). */
    public int cantidadObservadores() {
        return tablero.cantidadObservadores();
    }

    public void esperar() {
        com.waitForShutdown();
    }

    @Override
    public synchronized void close() {
        // synchronized: un segundo llamador espera a que el primero termine de cerrar; despues ve cerrado=true y sale
        if (!cerrado) {
            cerrado = true;
            com.destroy();
            repositorio.cerrar();
        }
    }

    // ------------------------------------------------------------------ configuracion

    private static RepositorioDatos crearRepositorio(Properties props) {
        String tipo = props.getPropertyWithDefault("Ami.Repositorio", "jdbc").trim().toLowerCase(Locale.ROOT);
        switch (tipo) {
            case "jdbc":
                // la clave sale de AMI_BD_CLAVE; Bd.Grupo = conexiones (ir a la par de Ice.ThreadPool.Server.Size)
                return new RepositorioJdbc(ConexionBD.desde(props), ConexionBD.tamanoGrupoDesde(props));
            case "memoria":
                // Sin PostgreSQL: topologia desde los CSV del dataset y usuarios de demostracion (clave = usuario)
                Path dataset = Paths.get(props.getPropertyWithDefault("Ami.Dataset", "datos-muestra/m1"));
                Topologia t = LectorTopologiaCsv.leer(dataset);
                RepositorioMemoria memoria = new RepositorioMemoria();
                memoria.cargarTopologia(t);
                memoria.sembrarUsuariosDemo(new MapaTopologia(t).zonas());
                return memoria;
            default:
                throw new IllegalArgumentException("Ami.Repositorio debe ser jdbc o memoria, no '" + tipo + "'");
        }
    }

    /** La topologia del repositorio; sin ella el monolito no puede ubicar transformadores ni zonas. */
    private static Topologia leerTopologia(RepositorioDatos repositorio) {
        try {
            Topologia t = repositorio.obtenerTopologia();
            if (t == null || t.transformadores.length == 0) {
                throw new IllegalStateException("El repositorio no tiene topologia (cargue los datos primero, "
                        + "p. ej. ./gradlew :comun:cargarDatos)");
            }
            return t;
        } catch (SmartGrid.ErrorAmi e) {
            throw new IllegalStateException("No se pudo leer la topologia: " + e.razon, e);
        }
    }

    private static ConfigAnalitica configAnalitica(Properties props) {
        MetodoEnergia metodo = MetodoEnergia.valueOf(
                props.getPropertyWithDefault("Ami.MetodoEnergia", "ULTIMA_MENOS_ULTIMA_MES_ANTERIOR").trim());
        double umbral = Double.parseDouble(props.getPropertyWithDefault("Ami.UmbralAltoRiesgoPct",
                String.valueOf(ConfigAnalitica.UMBRAL_POR_DEFECTO)));
        int meses = props.getPropertyAsIntWithDefault("Ami.MesesConsecutivosCritico",
                ConfigAnalitica.MESES_CRITICO_POR_DEFECTO);
        return new ConfigAnalitica(umbral, meses, metodo);
    }

    /** Pasa las propiedades Eventos.CODIGO=CATEGORIA de ICE a java.util.Properties (lo que espera CodigosEvento). */
    private static java.util.Properties propiedadesEventos(Properties props) {
        java.util.Properties p = new java.util.Properties();
        props.getPropertiesForPrefix("Eventos.").forEach(p::setProperty);
        return p;
    }

    /** Lee el .cfg (primer argumento) y permite sobreescribir propiedades con --Nombre=valor. */
    static Properties cargarConfiguracion(String[] args) {
        Properties props = Util.createProperties();
        String ruta = (args.length > 0 && !args[0].startsWith("--")) ? args[0] : "config/monolito.cfg";
        props.load(ruta);
        boolean primeroEsRuta = args.length > 0 && !args[0].startsWith("--");
        String[] resto = args;
        for (String prefijo : PREFIJOS) {
            resto = props.parseCommandLineOptions(prefijo, resto);
        }
        // lo que ningun prefijo reclamo (salvo la ruta del .cfg) es un argumento mal escrito: se avisa, no se ignora
        for (int i = primeroEsRuta ? 1 : 0; i < resto.length; i++) {
            System.err.println("[monolito] AVISO: argumento no reconocido e ignorado: " + resto[i]);
        }
        // propiedades Ami.* y Bd.* con nombre desconocido (error de digitacion en el .cfg o en --Nombre=valor)
        for (String prefijo : new String[] {"Ami.", "Bd."}) {
            for (String nombre : props.getPropertiesForPrefix(prefijo).keySet()) {
                if (!PROPIEDADES_CONOCIDAS.contains(nombre)) {
                    System.err.println("[monolito] AVISO: propiedad desconocida (se ignora): " + nombre);
                }
            }
        }
        return props;
    }

    private static boolean resumenImpreso = false;   // protegido por el monitor de la clase (ver apagarTodo)

    /**
     * Apagado ordenado: cerrar servidor, cerrar escritor (fila final) e imprimir el resumen UNA sola vez.
     * Es synchronized: si main y el shutdown hook llegan a la vez, el segundo espera a que el primero termine
     * de imprimir (asi la JVM no corta la linea del resumen a medias) y despues no repite nada.
     */
    static synchronized void apagarTodo(ServidorMonolito servidor, EscritorResumenCsv escritor) {
        servidor.close();
        escritor.close();
        if (!resumenImpreso) {
            resumenImpreso = true;
            System.out.println("[monolito] resumen: " + servidor.ingesta().resumen());
        }
    }

    public static void main(String[] args) {
        Properties props = cargarConfiguracion(args);
        String tipoRepositorio = props.getPropertyWithDefault("Ami.Repositorio", "jdbc").trim();
        if (tipoRepositorio.equalsIgnoreCase("memoria")) {
            System.err.println("==============================================================================");
            System.err.println("MODO MEMORIA: sin PostgreSQL, usuarios de demostracion activos; no usar para medir");
            System.err.println("==============================================================================");
        }
        ServidorMonolito servidor = new ServidorMonolito(props);
        // Instrumentacion: una fila de contadores cada Ami.ResumenSeg segundos (sobrevive aunque no corra el shutdown hook)
        int resumenSeg = Math.max(1, props.getPropertyAsIntWithDefault("Ami.ResumenSeg", 5));
        Path carpeta = Paths.get(props.getPropertyWithDefault("Ami.ResultadosCarpeta", "resultados"));
        String sello = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        EscritorResumenCsv escritor = new EscritorResumenCsv(servidor.ingesta(),
                carpeta.resolve("monolito-resumen-" + sello + ".csv"));
        try {
            escritor.iniciar(resumenSeg);
        } catch (java.io.IOException e) {
            System.err.println("[monolito] AVISO: no se pudo crear el CSV de resumen: " + e.getMessage());
        }
        // Orden unico de apagado (Ctrl+C o "salir"): cerrar servidor, fila final del CSV, resumen (una sola vez)
        Runnable apagar = () -> apagarTodo(servidor, escritor);
        Runtime.getRuntime().addShutdownHook(new Thread(apagar));
        // "salir" por la entrada estandar apaga ordenadamente; EOF (stdin cerrado) no apaga nada
        LectorComandos.iniciar(System.in, servidor::close);
        System.out.println("[monolito] repositorio=" + tipoRepositorio
                + " escuchando en " + props.getProperty("Monolito.Endpoints")
                + " (escriba 'salir' para apagar; resumen cada " + resumenSeg + " s en " + carpeta + ")");
        servidor.esperar();
        apagar.run();
    }
}
