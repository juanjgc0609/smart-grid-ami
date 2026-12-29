package ami.cliente.modelo;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

// MVC, Modelo: estado de los transformadores del operador, agrupado por zona y circuito.
// Lo escribe el hilo de ICE (callbacks) y lo lee la vista/controlador, por eso los metodos son synchronized.
// No conoce la vista: solo avisa a sus OyenteModelo (Observer local), siempre FUERA del bloqueo.
public class ModeloRed {

    private static final int MAX_PENDIENTES = 100_000;   // tope del buffer de cambios previos a la foto

    private final Map<String, EstadoTransformador> porId = new HashMap<>();
    private final List<EstadoTransformador> pendientes = new ArrayList<>();   // cambios llegados antes de la foto
    private final Deque<EstadoTransformador> alertas = new ArrayDeque<>();
    private final int maxAlertas;
    private final List<OyenteModelo> oyentes = new CopyOnWriteArrayList<>();
    private boolean hayFoto = false;
    private long aplicados = 0;
    private long ignorados = 0;
    // Instrumentacion (la lee la sonda al terminar)
    private int fotosRecibidas = 0;
    private int resuscripciones = 0;     // fotos recibidas al re-suscribir (no cuentan en fotosRecibidas)
    // Totales ACUMULADOS de todas las fotos recibidas (cada aplicarFoto suma; no es el estado actual del modelo).
    private int estadosEnFotos = 0;
    private int criticosEnFotos = 0;
    private long cambiosRecibidos = 0;     // todos los que llegan por callback, tambien los que esperan la foto

    public ModeloRed(int maxAlertas) {
        this.maxAlertas = maxAlertas;
    }

    public void agregarOyente(OyenteModelo oyente) {
        oyentes.add(oyente);
    }

    // Foto inicial (o refresco). Mezcla con lo que ya haya sin retroceder en el tiempo y luego
    // aplica los cambios que llegaron antes de la foto.
    public void aplicarFoto(EstadoTransformador[] estados) {
        aplicarFoto(estados, false);
    }

    // Foto de una re-suscripcion (VigilanteSuscripcion): se aplica igual, pero se cuenta aparte y no suma
    // a fotosRecibidas/estadosEnFotos/criticosEnFotos, que describen solo la foto inicial de la medicion.
    public void aplicarFotoResuscripcion(EstadoTransformador[] estados) {
        aplicarFoto(estados, true);
    }

    private void aplicarFoto(EstadoTransformador[] estados, boolean resuscripcion) {
        List<EstadoTransformador> nuevasAlertas = new ArrayList<>();
        int total;
        synchronized (this) {
            if (resuscripcion) {
                resuscripciones++;
            } else {
                fotosRecibidas++;
                estadosEnFotos += estados.length;
            }
            for (EstadoTransformador e : estados) {
                if (!resuscripcion && esCritico(e.estado)) {
                    criticosEnFotos++;
                }
                EstadoTransformador actual = porId.get(e.transformerId);
                if (actual == null || e.tsMedicion >= actual.tsMedicion) {
                    porId.put(e.transformerId, e);
                }
            }
            hayFoto = true;
            for (EstadoTransformador c : pendientes) {
                aplicarUno(c, nuevasAlertas);
            }
            pendientes.clear();
            total = porId.size();
        }
        for (OyenteModelo o : oyentes) {
            o.fotoAplicada(total);
            for (EstadoTransformador a : nuevasAlertas) {
                o.alertaNueva(a);
            }
        }
    }

    // Cambios recibidos por el callback. Si aun no hay foto se guardan para despues.
    public void aplicarCambios(EstadoTransformador[] cambios) {
        List<EstadoTransformador> nuevasAlertas = new ArrayList<>();
        synchronized (this) {
            cambiosRecibidos += cambios.length;
            if (!hayFoto) {
                for (EstadoTransformador c : cambios) {
                    if (pendientes.size() < MAX_PENDIENTES) {
                        pendientes.add(c);
                    }
                }
                return;
            }
            for (EstadoTransformador c : cambios) {
                aplicarUno(c, nuevasAlertas);
            }
        }
        for (EstadoTransformador a : nuevasAlertas) {
            for (OyenteModelo o : oyentes) {
                o.alertaNueva(a);
            }
        }
    }

    // Debe llamarse con el bloqueo tomado.
    private void aplicarUno(EstadoTransformador c, List<EstadoTransformador> nuevasAlertas) {
        EstadoTransformador actual = porId.get(c.transformerId);
        if (actual != null && c.tsMedicion < actual.tsMedicion) {
            ignorados++;   // cambio mas viejo que lo que ya tenemos
            return;
        }
        porId.put(c.transformerId, c);
        aplicados++;
        boolean cambioDeEstado = actual == null || actual.estado != c.estado;
        if (esCritico(c.estado) && cambioDeEstado) {
            alertas.addFirst(c);
            while (alertas.size() > maxAlertas) {
                alertas.removeLast();
            }
            nuevasAlertas.add(c);
        }
    }

    private static boolean esCritico(EstadoOperativo e) {
        return e == EstadoOperativo.Critico || e == EstadoOperativo.SinServicio;
    }

    // ---- consultas (devuelven copias, nunca estructuras internas) ----

    public synchronized boolean hayFoto() {
        return hayFoto;
    }

    public synchronized int cantidad() {
        return porId.size();
    }

    public synchronized EstadoTransformador obtener(String transformerId) {
        return porId.get(transformerId);
    }

    public synchronized int resuscripciones() {
        return resuscripciones;
    }

    public synchronized int fotosRecibidas() {
        return fotosRecibidas;
    }

    public synchronized int estadosEnFotos() {
        return estadosEnFotos;
    }

    public synchronized int criticosEnFotos() {
        return criticosEnFotos;
    }

    public synchronized long cambiosRecibidos() {
        return cambiosRecibidos;
    }

    public synchronized long cambiosAplicados() {
        return aplicados;
    }

    public synchronized long cambiosIgnorados() {
        return ignorados;
    }

    // Conteo global por estado (todos los estados aparecen, aunque sea en 0).
    public synchronized Map<EstadoOperativo, Integer> contadores() {
        return contar(porId.values());
    }

    // Un renglon por circuito, ordenado por zona y circuito.
    public synchronized List<ResumenCircuito> resumenPorCircuito() {
        Map<String, List<EstadoTransformador>> grupos = new TreeMap<>();
        for (EstadoTransformador e : porId.values()) {
            grupos.computeIfAbsent(e.zona + "|" + e.circuitId, k -> new ArrayList<>()).add(e);
        }
        List<ResumenCircuito> resumen = new ArrayList<>();
        for (List<EstadoTransformador> g : grupos.values()) {
            resumen.add(new ResumenCircuito(g.get(0).zona, g.get(0).circuitId, contar(g)));
        }
        return resumen;
    }

    // Transformadores ordenados; filtro vacio = todos; si no, coincide con circuito, id o parte de la zona.
    public synchronized List<EstadoTransformador> transformadores(String filtro) {
        List<EstadoTransformador> lista = new ArrayList<>();
        for (EstadoTransformador e : porId.values()) {
            if (filtro == null || filtro.isBlank()
                    || e.circuitId.equalsIgnoreCase(filtro)
                    || e.transformerId.equalsIgnoreCase(filtro)
                    || e.zona.toLowerCase().contains(filtro.toLowerCase())) {
                lista.add(e);
            }
        }
        lista.sort(Comparator.comparing((EstadoTransformador e) -> e.zona)
                .thenComparing(e -> e.circuitId).thenComparing(e -> e.transformerId));
        return lista;
    }

    // Ultimas alertas, la mas reciente primero.
    public synchronized List<EstadoTransformador> ultimasAlertas() {
        return new ArrayList<>(alertas);
    }

    private static Map<EstadoOperativo, Integer> contar(Iterable<EstadoTransformador> estados) {
        Map<EstadoOperativo, Integer> m = new EnumMap<>(EstadoOperativo.class);
        for (EstadoOperativo e : EstadoOperativo.values()) {
            m.put(e, 0);
        }
        for (EstadoTransformador t : estados) {
            m.merge(t.estado, 1, Integer::sum);
        }
        return m;
    }
}
