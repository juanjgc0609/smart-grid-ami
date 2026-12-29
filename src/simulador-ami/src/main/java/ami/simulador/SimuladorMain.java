package ami.simulador;

import ami.comun.eventos.CodigosEvento;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.util.HashMap;
import java.util.Map;

/**
 * Edge AMI Simulator. Uso: SimuladorMain [ruta.cfg] [--Propiedad=valor ...]   (tambien --Ice.Config=ruta.cfg)
 * Sin ruta usa config/simulador-monolito.cfg. Las rutas relativas se cuentan desde proyecto/src.
 * Lee la configuracion, crea el Communicator de Ice, corre la simulacion y al final (o con Ctrl+C) vuelca las metricas.
 */
public final class SimuladorMain {
    /** Prefijos de propiedades que se aceptan por linea de comandos (sobrescriben lo del .cfg). */
    private static final String[] PREFIJOS = {"Ice", "Simulador", "Dataset", "Indice", "Ingesta", "Registro",
        "Fallos", "Resultados", "Eventos"};

    private SimuladorMain() { }

    public static void main(String[] args) throws Exception {
        Properties props = cargarConfiguracion(args);
        ConfigSimulador cfg;
        try {
            cfg = ConfigSimulador.desde(aMapa(props));
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        CodigosEvento codigos = new CodigosEvento(aJava(props));
        InitializationData datos = new InitializationData();
        datos.properties = props;
        Communicator com = Util.initialize(datos);
        Simulador simulador = null;
        try {
            simulador = Simulador.crear(cfg, com, codigos);
            final Simulador s = simulador;
            // Ctrl+C o kill: apagado limpio (detiene el scheduler, espera envios en curso, vuelca metricas)
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                s.terminar();
                com.destroy();
            }, "apagado-simulador"));
            simulador.ejecutar();
        } catch (Exception e) {
            System.err.println("[simulador] error: " + e);
            e.printStackTrace();
            System.exit(1);
        } finally {
            if (simulador != null) {
                simulador.terminar();
            }
            com.destroy();
        }
    }

    private static Properties cargarConfiguracion(String[] args) {
        Properties props = Util.createProperties();
        String ruta = "config/simulador-monolito.cfg";
        java.util.List<String> resto = new java.util.ArrayList<>();
        for (String a : args) {
            if (a.startsWith("--Ice.Config=")) {
                ruta = a.substring("--Ice.Config=".length());
            } else if (!a.startsWith("--")) {
                ruta = a;                                   // primer argumento posicional = ruta del .cfg
            } else {
                resto.add(a);
            }
        }
        props.load(ruta);
        String[] pendientes = resto.toArray(new String[0]);
        for (String prefijo : PREFIJOS) {
            pendientes = props.parseCommandLineOptions(prefijo, pendientes);
        }
        if (pendientes.length > 0) throw new IllegalArgumentException("Argumentos desconocidos: " + java.util.Arrays.toString(pendientes));
        return props;
    }

    private static Map<String, String> aMapa(Properties props) {
        return new HashMap<>(props.getPropertiesForPrefix(""));
    }

    private static java.util.Properties aJava(Properties props) {
        java.util.Properties p = new java.util.Properties();
        p.putAll(props.getPropertiesForPrefix("Eventos."));
        return p;
    }
}
