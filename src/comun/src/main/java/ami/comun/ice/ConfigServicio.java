package ami.comun.ice;

import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Configuracion de un servicio: lee el .cfg (primer argumento, o config/&lt;servicio&gt;.cfg) y deja que
 * cualquier propiedad se sobrescriba en la linea de comandos con --Nombre=valor. Nada de IPs ni puertos en el codigo.
 * Avisa (no falla) de los argumentos que no entiende y de las propiedades Ami.* y Bd.* desconocidas: casi siempre
 * son errores de digitacion. Igual que el monolito, pero sirve a todos los servicios.
 */
public final class ConfigServicio {

    /** Propiedades Ami.* que leen las clases comunes (ArranqueServicio, Localizador, AnuncioRegistro, EntregadorEnPool...). */
    public static final Set<String> PROPIEDADES_COMUNES = Set.of(
            "Ami.IdInstancia", "Ami.LatidoSeg", "Ami.RelocalizarSeg", "Ami.TimeoutLlamadaMs",
            "Ami.ResumenSeg", "Ami.ResultadosCarpeta", "Ami.HilosNotificador", "Ami.TimeoutObservadorMs");

    private ConfigServicio() { }

    /**
     * @param args           argumentos del main: [ruta.cfg] [--Propiedad=valor ...]
     * @param nombreServicio para el .cfg por defecto y para los avisos
     * @param conocidas      propiedades Ami.* y Bd.* propias del servicio (las comunes se aceptan siempre)
     */
    public static Properties cargar(String[] args, String nombreServicio, Set<String> conocidas) {
        return cargar(args, nombreServicio, conocidas, mensaje -> System.err.println(mensaje));
    }

    /** Igual, pero los avisos van a `avisar` (las pruebas los recogen). */
    public static Properties cargar(String[] args, String nombreServicio, Set<String> conocidas,
                                    Consumer<String> avisar) {
        Properties props = Util.createProperties();
        boolean primeroEsRuta = args.length > 0 && !args[0].startsWith("--");
        String ruta = primeroEsRuta ? args[0] : "config/" + nombreServicio + ".cfg";
        props.load(ruta);
        for (int i = primeroEsRuta ? 1 : 0; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--") || a.length() == 2) {
                avisar.accept("[" + nombreServicio + "] AVISO: argumento no reconocido e ignorado: " + a);
                continue;
            }
            int igual = a.indexOf('=');
            if (igual < 0) {
                props.setProperty(a.substring(2), "1");                      // --Nombre sin valor = 1, como Ice
            } else {
                props.setProperty(a.substring(2, igual), a.substring(igual + 1));
            }
        }
        Set<String> validas = new HashSet<>(PROPIEDADES_COMUNES);
        validas.addAll(conocidas);
        for (String prefijo : new String[] {"Ami.", "Bd."}) {
            for (String nombre : props.getPropertiesForPrefix(prefijo).keySet()) {
                if (!validas.contains(nombre)) {
                    avisar.accept("[" + nombreServicio + "] AVISO: propiedad desconocida (se ignora): " + nombre);
                }
            }
        }
        return props;
    }
}
