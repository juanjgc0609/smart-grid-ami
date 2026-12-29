package ami.comun.estado;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ObservadorEstadoPrx;
import ami.comun.dominio.MapaTopologia;
import ami.comun.seguridad.ControlAcceso;
import com.zeroc.Ice.Identity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Observer: Subject. Guarda la foto del estado de cada transformador y la lista de observadores
 * (cada uno con sus zonas). publicar() actualiza la foto y notifica a cada observador SOLO los cambios
 * de sus zonas; quien falla se retira. La forma de entregar la da el Entregador (sincrona o asincrona).
 * suscribir() registra al observador y calcula la foto inicial bajo el mismo candado, asi no se pierde
 * ni se duplica ningun cambio entre la foto y las notificaciones (el cliente compara tsMedicion).
 */
public class TableroEstado {

    /** Un observador suscrito con las zonas que puede ver. */
    private static final class Suscripcion {
        final ObservadorEstadoPrx observador;
        final String[] zonas;

        Suscripcion(ObservadorEstadoPrx observador, String[] zonas) {
            this.observador = observador;
            this.zonas = zonas;
        }
    }

    private final Entregador entregador;
    private final Object candado = new Object();
    private final Map<String, EstadoTransformador> foto = new TreeMap<>();        // por transformerId
    private final Map<Identity, Suscripcion> observadores = new LinkedHashMap<>();

    public TableroEstado(Entregador entregador) {
        this.entregador = entregador;
    }

    /** Estado Normal para cada transformador de la topologia (punto de partida de la foto). */
    public static EstadoTransformador[] estadosIniciales(MapaTopologia mapa) {
        List<EstadoTransformador> lista = new ArrayList<>();
        for (String t : mapa.transformadores()) {
            lista.add(new EstadoTransformador(t, mapa.circuitoDe(t), mapa.zonaDe(t),
                    EstadoOperativo.Normal, "NORMAL", 0L, 0L));
        }
        return lista.toArray(new EstadoTransformador[0]);
    }

    /** Pone la foto inicial (sin notificar a nadie). */
    public void inicializar(EstadoTransformador[] iniciales) {
        synchronized (candado) {
            for (EstadoTransformador e : iniciales) {
                foto.put(e.transformerId, e);
            }
        }
    }

    /**
     * Carga el estado recuperado del repositorio tras un reinicio, SIN notificar a nadie. Solo toma los
     * transformadores que ya estan en el tablero (topologia) y cuyo tsMedicion supera al actual.
     * Devuelve cuantos restauro.
     */
    public int restaurar(EstadoTransformador[] guardados) {
        int restaurados = 0;
        synchronized (candado) {
            for (EstadoTransformador g : guardados) {
                EstadoTransformador actual = foto.get(g.transformerId);
                if (actual != null && g.tsMedicion > actual.tsMedicion) {
                    // circuito y zona vienen de la topologia; del guardado solo estado, ultimo evento y tiempos
                    foto.put(g.transformerId, new EstadoTransformador(g.transformerId, actual.circuitId, actual.zona,
                            g.estado, g.ultimoEvento, g.tsMedicion, g.tsEmisionOrigen));
                    restaurados++;
                }
            }
        }
        return restaurados;
    }

    /** Registra al observador y devuelve la foto inicial de SUS zonas, todo bajo el mismo candado. */
    public EstadoTransformador[] suscribir(ObservadorEstadoPrx observador, String[] zonas) {
        synchronized (candado) {
            if (observador != null) {
                observadores.put(observador.ice_getIdentity(), new Suscripcion(observador, zonas.clone()));
            }
            return filtrar(todos(), zonas);
        }
    }

    public void cancelar(ObservadorEstadoPrx observador) {
        if (observador != null) {
            retirar(observador.ice_getIdentity());
        }
    }

    /** Foto actual de las zonas dadas. */
    public EstadoTransformador[] consultar(String[] zonas) {
        synchronized (candado) {
            return filtrar(todos(), zonas);
        }
    }

    public int cantidadObservadores() {
        synchronized (candado) {
            return observadores.size();
        }
    }

    /** Actualiza la foto con los cambios y los notifica a cada observador segun sus zonas. */
    public void publicar(EstadoTransformador[] cambios) {
        if (cambios.length == 0) {
            return;
        }
        List<Suscripcion> destinos;
        synchronized (candado) {                       // foto y lista de observadores quedan coherentes
            for (EstadoTransformador e : cambios) {
                foto.put(e.transformerId, e);
            }
            destinos = new ArrayList<>(observadores.values());
        }
        for (Suscripcion s : destinos) {               // la entrega va FUERA del candado: no bloquea a los demas
            EstadoTransformador[] suyos = filtrar(cambios, s.zonas);
            if (suyos.length > 0) {
                Identity id = s.observador.ice_getIdentity();
                entregador.entregar(s.observador, suyos, () -> retirar(id));
            }
        }
    }

    private void retirar(Identity id) {
        synchronized (candado) {
            observadores.remove(id);
        }
    }

    private EstadoTransformador[] todos() {
        return foto.values().toArray(new EstadoTransformador[0]);
    }

    private static EstadoTransformador[] filtrar(EstadoTransformador[] estados, String[] zonas) {
        return ControlAcceso.filtrarPorZonas(estados, zonas);
    }
}
