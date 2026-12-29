package ami.comun.ice;

import SmartGrid.RegistroServiciosPrx;
import ami.comun.metricas.EscritorMetricasCsv;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Endpoint;
import com.zeroc.Ice.IPEndpointInfo;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongSupplier;

/**
 * Esqueleto comun de un proceso-servicio ICE: crea el communicator y el adaptador "&lt;Adaptador&gt;" (sus endpoints
 * salen de &lt;Adaptador&gt;.Endpoints en el .cfg), publica los servants, anuncia en el Registro (Broker), escribe
 * las metricas CSV y atiende "salir" por la entrada estandar.
 *
 * Uso tipico en el main de un servicio:
 * <pre>
 *   Properties props = ConfigServicio.cargar(args, "cola", CONOCIDAS);
 *   ArranqueServicio s = new ArranqueServicio("cola", "Cola", props);
 *   s.agregar(servant, "ColaDatagramas");
 *   s.anunciar("ColaDatagramas", "ColaDatagramas");     // tipo en el registro, identidad del servant
 *   s.metrica("encoladas", servant::encoladas);
 *   s.activar();
 *   s.esperarYApagar();
 * </pre>
 * Apagado: UN solo camino, apagar(): retirar del registro, fila final del CSV, destruir el communicator y, al
 * final, los ganchos de alApagar (cerrar el repositorio, etc.). Lo usan el gancho de la JVM (Ctrl+C / kill) y
 * el comando "salir"; es bloqueante: todos los llamadores vuelven cuando el apagado termino.
 */
public class ArranqueServicio implements AutoCloseable {

    private static final class Anuncio {
        final String tipo;
        final String identidad;

        Anuncio(String tipo, String identidad) {
            this.tipo = tipo;
            this.identidad = identidad;
        }
    }

    private final String servicio;
    private final String nombreAdaptador;
    private final Properties props;
    private final Communicator com;
    private final ObjectAdapter adaptador;
    private final List<Anuncio> anuncios = new ArrayList<>();
    private final LinkedHashMap<String, LongSupplier> metricas = new LinkedHashMap<>();
    private final List<Runnable> ganchos = new ArrayList<>();

    private String idInstancia;                       // se conoce al activar (lleva el puerto real)
    private AnuncioRegistro anuncio;                  // null si no hay Registro.Proxy o aun no se activo
    private EscritorMetricasCsv escritor;             // null si Ami.ResumenSeg = 0 o fallo su creacion
    private boolean activado = false;                 // protegido por this
    private boolean apagando = false;                 // protegido por this
    private boolean ganchoInstalado = false;          // protegido por this
    private final CountDownLatch apagado = new CountDownLatch(1);

    /**
     * @param servicio nombre del servicio (para el CSV y los mensajes)
     * @param adaptador nombre del adaptador ICE (su endpoint es &lt;adaptador&gt;.Endpoints)
     * @param props     propiedades ya cargadas (ConfigServicio.cargar)
     * @throws IllegalArgumentException si falta &lt;adaptador&gt;.Endpoints (el servicio no seria alcanzable)
     */
    public ArranqueServicio(String servicio, String adaptador, Properties props) {
        this.servicio = servicio;
        this.nombreAdaptador = adaptador;
        this.props = props;
        if (props.getProperty(adaptador + ".Endpoints").isEmpty()) {
            throw new IllegalArgumentException("Falta la propiedad " + adaptador + ".Endpoints en el .cfg");
        }
        Communicator creado = null;
        try {
            InitializationData datos = new InitializationData();
            datos.properties = props;
            creado = Util.initialize(datos);
            this.com = creado;
            this.adaptador = com.createObjectAdapter(adaptador);
        } catch (RuntimeException e) {
            if (creado != null) {
                creado.destroy();                 // arranque fallido (p. ej. puerto ocupado): no deja nada abierto
            }
            throw e;
        }
    }

    public Properties props() {
        return props;
    }

    public Communicator communicator() {
        return com;
    }

    public ObjectAdapter adaptador() {
        return adaptador;
    }

    /** Identidad de esta instancia en el registro: Ami.IdInstancia o &lt;adaptador&gt;-&lt;host&gt;-&lt;puerto&gt;. Valida tras activar(). */
    public synchronized String idInstancia() {
        return idInstancia;
    }

    /** Publica un servant con la identidad dada (por convencion, el nombre de su interfaz). */
    public ObjectPrx agregar(com.zeroc.Ice.Object servant, String identidad) {
        return adaptador.add(servant, Util.stringToIdentity(identidad));
    }

    /** Anunciara en el registro el servant `identidad` bajo `tipo` (ya agregado). Llamar antes de activar(). */
    public synchronized void anunciar(String tipo, String identidad) {
        exigirNoActivado();
        anuncios.add(new Anuncio(tipo, identidad));
    }

    /** Una columna del CSV de metricas: el contador acumulado. Llamar antes de activar(). */
    public synchronized void metrica(String nombre, LongSupplier valor) {
        exigirNoActivado();
        metricas.put(nombre, valor);
    }

    /** Se ejecuta al final del apagado, despues de destruir el communicator (cerrar el repositorio, parar hilos propios). */
    public synchronized void alApagar(Runnable gancho) {
        ganchos.add(gancho);
    }

    private void exigirNoActivado() {
        if (activado) {
            throw new IllegalStateException("el servicio ya fue activado");
        }
    }

    /** Activa el adaptador y arranca el CSV de metricas y el anuncio al registro (si hay Registro.Proxy). */
    public void activar() {
        synchronized (this) {
            exigirNoActivado();
            if (apagando) {
                throw new IllegalStateException("el servicio ya se apago");
            }
            activado = true;
        }
        try {
            adaptador.activate();
            String id = props.getProperty("Ami.IdInstancia");
            synchronized (this) {
                idInstancia = id.isEmpty() ? nombreAdaptador + "-" + hostYPuerto() : id;
            }
            iniciarMetricas();
            iniciarAnuncio();
        } catch (RuntimeException e) {
            apagar();
            throw e;
        }
    }

    private String hostYPuerto() {
        Endpoint[] endpoints = adaptador.getEndpoints();
        if (endpoints.length > 0 && endpoints[0].getInfo() instanceof IPEndpointInfo) {
            IPEndpointInfo info = (IPEndpointInfo) endpoints[0].getInfo();
            return calcularHostYPuerto(info.host, info.port);
        }
        return "local-" + System.nanoTime();
    }

    /** Sin -h en el endpoint se usa el nombre de la maquina, para que dos maquinas con el mismo puerto no se pisen. */
    static String calcularHostYPuerto(String host, int puerto) {
        if (host == null || host.isEmpty()) {
            try {
                host = java.net.InetAddress.getLocalHost().getHostName();
            } catch (java.net.UnknownHostException | RuntimeException e) {
                host = "local";
            }
        }
        return host + "-" + puerto;
    }

    private void iniciarMetricas() {
        int segundos = props.getPropertyAsIntWithDefault("Ami.ResumenSeg", 5);
        if (segundos <= 0) {
            return;                                   // Ami.ResumenSeg=0 apaga el CSV
        }
        Path carpeta = Paths.get(props.getPropertyWithDefault("Ami.ResultadosCarpeta", "resultados"));
        EscritorMetricasCsv nuevo = new EscritorMetricasCsv(
                EscritorMetricasCsv.archivoPara(carpeta, servicio, idInstancia()), metricas);
        try {
            nuevo.iniciar(segundos);
            synchronized (this) {
                escritor = nuevo;
            }
        } catch (IOException e) {
            System.err.println("[" + servicio + "] ERROR: no se pudo crear el CSV de metricas en " + carpeta
                    + " (se aborta el arranque): " + e);
            nuevo.close();                            // sin cabecera: no escribe nada
            throw new IllegalStateException("No se pudo crear el CSV de metricas", e);
        }
    }

    private void iniciarAnuncio() {
        RegistroServiciosPrx registro = Localizador.registroDe(com);
        if (registro == null || anuncios.isEmpty()) {
            return;                                   // el registro mismo, o un servicio sin nada que anunciar
        }
        AnuncioRegistro nuevo = new AnuncioRegistro(registro, idInstancia(),
                props.getPropertyAsIntWithDefault("Ami.LatidoSeg", 5),            // [PENDIENTE: calibrar]
                props.getPropertyAsIntWithDefault("Ami.TimeoutLlamadaMs", 2000));
        for (Anuncio a : anuncios) {
            nuevo.agregar(a.tipo, adaptador.createProxy(Util.stringToIdentity(a.identidad)));
        }
        synchronized (this) {
            anuncio = nuevo;
        }
        nuevo.iniciar();
    }

    /**
     * Para el main: instala el gancho de la JVM (Ctrl+C, kill), arranca la consola ("salir" apaga; EOF no),
     * espera a que el communicator termine y apaga. Vuelve cuando el apagado ya termino.
     */
    public void esperarYApagar() {
        synchronized (this) {
            if (!ganchoInstalado) {
                ganchoInstalado = true;
                Runtime.getRuntime().addShutdownHook(new Thread(this::apagar, "apagado-" + servicio));
            }
        }
        ConsolaApagado.iniciar(System.in, this::apagar);
        System.out.println("[" + servicio + "] " + idInstancia() + " escuchando en "
                + props.getProperty(nombreAdaptador + ".Endpoints") + " (escriba 'salir' para apagar)");
        com.waitForShutdown();
        apagar();
    }

    /**
     * Unico camino de apagado: retirar del registro, destruir el communicator, fila final del CSV, ganchos.
     * La fila final va despues de destroy() para contar lo despachado durante el destroy (los contadores son
     * memoria y siguen accesibles); los ganchos no dependen del CSV.
     * Bloqueante: el primer llamador lo hace y los demas esperan a que termine.
     */
    public void apagar() {
        boolean soyElPrimero;
        AnuncioRegistro anuncioActual;
        EscritorMetricasCsv escritorActual;
        List<Runnable> ganchosActuales;
        synchronized (this) {
            soyElPrimero = !apagando;
            apagando = true;
            anuncioActual = anuncio;
            escritorActual = escritor;
            ganchosActuales = new ArrayList<>(ganchos);
        }
        if (!soyElPrimero) {
            try {
                apagado.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return;
        }
        try {
            if (anuncioActual != null) {
                try {
                    anuncioActual.retirar();                       // 1. los clientes dejan de recibir este proxy
                } catch (RuntimeException e) {
                    System.err.println("[" + servicio + "] error al retirar del registro: " + e);
                }
            }
            try {
                com.destroy();                                     // 2. termina las llamadas en curso y cierra todo
            } catch (RuntimeException e) {
                System.err.println("[" + servicio + "] error al destruir el communicator: " + e);
            }
            if (escritorActual != null) {
                try {
                    escritorActual.close();                        // 3. fila final con los contadores
                } catch (RuntimeException e) {
                    System.err.println("[" + servicio + "] error al cerrar el CSV: " + e);
                }
            }
            for (Runnable g : ganchosActuales) {                   // 4. recursos propios del servicio
                try {
                    g.run();
                } catch (RuntimeException e) {
                    System.err.println("[" + servicio + "] error en un gancho de apagado: " + e);
                }
            }
        } finally {
            apagado.countDown();
        }
    }

    public boolean estaApagado() {
        return apagado.getCount() == 0;
    }

    @Override
    public void close() {
        apagar();
    }
}
