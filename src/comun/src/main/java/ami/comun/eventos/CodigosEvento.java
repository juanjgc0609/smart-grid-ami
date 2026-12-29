package ami.comun.eventos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Tabla configurable codigo de evento -> categoria.
 * Los codigos del dataset anual real (756.864.000 filas) son solo tres:
 * NORMAL (756.825.555), VOLTAGE_SAG (38.400) y TAMPER_ALARM (45).
 * Un codigo desconocido se categoriza como DESCONOCIDO y se trata como alerta (no se descarta).
 * Es inmutable despues de construida: segura entre hilos.
 */
public class CodigosEvento {

    /**
     * Categoria de un evento con sus atributos: asi anadir una categoria es un solo cambio.
     * prioridad: 1 = la mas alta, 4 = normal (no es evento).
     * gravedad: 0 = sin efecto, 1 = alerta, 2 = critico, 3 = sin servicio (ReglasEstado la traduce a EstadoOperativo;
     *           el estado de un transformador solo sube de gravedad, no baja).
     * esCritico: decide el carril de prioridad alta y el envio confiable.
     */
    public enum Categoria {
        NORMAL(4, 0, false),
        CAIDA_TENSION(3, 1, false),
        SOBRECARGA(2, 1, false),
        CORTE(1, 3, true),
        FRAUDE(1, 2, true),
        DESCONOCIDO(3, 1, false);

        public final int prioridad;
        public final int gravedad;
        public final boolean esCritico;

        Categoria(int prioridad, int gravedad, boolean esCritico) {
            this.prioridad = prioridad;
            this.gravedad = gravedad;
            this.esCritico = esCritico;
        }
    }

    private final Map<String, Categoria> tabla = new HashMap<>();

    /** Valores por defecto. */
    public CodigosEvento() {
        tabla.put("NORMAL", Categoria.NORMAL);
        tabla.put("VOLTAGE_SAG", Categoria.CAIDA_TENSION);
        tabla.put("TAMPER_ALARM", Categoria.FRAUDE);       // el unico critico del dataset real
        // Los cuatro siguientes NO aparecen en el dataset anual. Se conservan porque la especificacion los menciona
        // como eventos posibles y los usa el modo sintetico del simulador.
        tabla.put("OVERLOAD", Categoria.SOBRECARGA);
        tabla.put("LAST_GASP", Categoria.CORTE);
        tabla.put("TAMPER", Categoria.FRAUDE);
        tabla.put("FRAUD", Categoria.FRAUDE);
    }

    /**
     * Valores por defecto mas lo que diga la configuracion: Eventos.&lt;CODIGO&gt;=&lt;categoria&gt;,
     * por ejemplo Eventos.VOLTAGE_SWELL=CAIDA_TENSION. Una categoria invalida lanza IllegalArgumentException.
     */
    public CodigosEvento(Properties config) {
        this();
        for (String clave : config.stringPropertyNames()) {
            if (clave.startsWith("Eventos.") && clave.length() > "Eventos.".length()) {
                String codigo = clave.substring("Eventos.".length()).trim().toUpperCase(Locale.ROOT);
                String valor = config.getProperty(clave).trim().toUpperCase(Locale.ROOT);
                try {
                    tabla.put(codigo, Categoria.valueOf(valor));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Categoria '" + config.getProperty(clave).trim()
                            + "' invalida en la propiedad " + clave + "; las validas son "
                            + java.util.Arrays.toString(Categoria.values()), e);
                }
            }
        }
    }

    /** Codigos cuya categoria es critica, ordenados (fuente de verdad de "que es critico" para el simulador). */
    public List<String> codigosCriticos() {
        List<String> lista = new ArrayList<>();
        for (Map.Entry<String, Categoria> e : tabla.entrySet()) {
            if (e.getValue().esCritico) {
                lista.add(e.getKey());
            }
        }
        Collections.sort(lista);
        return lista;
    }

    public Categoria categoriaDe(String codigo) {
        if (codigo == null) {
            return Categoria.DESCONOCIDO;
        }
        Categoria c = tabla.get(codigo.trim().toUpperCase(Locale.ROOT));
        return c == null ? Categoria.DESCONOCIDO : c;
    }
}
