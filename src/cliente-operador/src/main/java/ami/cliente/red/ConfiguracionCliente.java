package ami.cliente.red;

import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;

// Lee el .cfg (primer argumento) y permite sobreescribir propiedades con --Nombre=valor.
public final class ConfiguracionCliente {
    private static final String[] PREFIJOS =
            {"Ice", "Cliente", "Callback", "Sesion", "EstadoRed", "Analitica", "Registro", "Sonda", "Lanzador", "Ami"};

    private ConfiguracionCliente() {
    }

    public static Properties cargar(String[] args, String cfgPorDefecto) {
        Properties props = Util.createProperties();
        String ruta = (args.length > 0 && !args[0].startsWith("--")) ? args[0] : cfgPorDefecto;
        props.load(ruta);
        String[] resto = args;
        for (String prefijo : PREFIJOS) {
            resto = props.parseCommandLineOptions(prefijo, resto);
        }
        return props;
    }
}
