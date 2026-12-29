package ami.cliente.vista;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Sesion;
import ami.cliente.modelo.ResumenCircuito;
import ami.cliente.modelo.ResumenMes;
import java.io.PrintStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;

// MVC, Vista de consola: solo pinta texto. No llama a servicios ni decide nada.
// Los metodos son synchronized para que una alerta (hilo de ICE) no se mezcle con una tabla (hilo del teclado).
public class VistaConsola implements Vista {

    private final PrintStream out;

    public VistaConsola(PrintStream out) {
        this.out = out;
    }

    @Override
    public synchronized void mostrarPrompt() {
        out.print("> ");
        out.flush();
    }

    @Override
    public synchronized void mostrarAyuda() {
        out.println("Comandos:");
        out.println("  login <usuario> <clave>        inicia sesion y suscribe al estado de la red");
        out.println("  estado                         resumen por zona y circuito");
        out.println("  transformadores [zona|circuito|id]   lista de transformadores");
        out.println("  alertas                        ultimas alertas criticas");
        out.println("  refrescar                      vuelve a pedir la foto completa");
        out.println("  balance <mesDesde> <mesHasta> [trabajadores]   balance anual (solo analista)");
        out.println("  ayuda | salir");
    }

    @Override
    public synchronized void mostrarMensaje(String texto) {
        out.println(texto);
    }

    @Override
    public synchronized void mostrarError(String texto) {
        out.println("ERROR: " + texto);
    }

    @Override
    public synchronized void mostrarSesion(Sesion s) {
        out.println("Sesion iniciada: " + s.usuario + " (rol " + s.rol + "), zonas: " + String.join("; ", s.zonas));
    }

    @Override
    public synchronized void mostrarResumen(List<ResumenCircuito> circuitos, Map<EstadoOperativo, Integer> total) {
        out.println("=== Estado de la red ===");
        String zonaActual = null;
        for (ResumenCircuito c : circuitos) {
            if (!c.zona().equals(zonaActual)) {
                zonaActual = c.zona();
                out.println("Zona: " + zonaActual);
            }
            out.println("  " + String.format("%-8s", c.circuitId()) + " transformadores=" + c.total() + "  " + conteo(c.porEstado()));
        }
        out.println("TOTAL " + conteo(total));
    }

    private static String conteo(Map<EstadoOperativo, Integer> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<EstadoOperativo, Integer> e : m.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append(' ');
        }
        return sb.toString().trim();
    }

    @Override
    public synchronized void mostrarTransformadores(String titulo, List<EstadoTransformador> lista) {
        out.println("=== " + titulo + " (" + lista.size() + ") ===");
        out.println(String.format("%-8s %-8s %-12s %-24s %s", "ID", "CIRCUITO", "ESTADO", "ULTIMO EVENTO", "MEDICION (UTC)"));
        for (EstadoTransformador e : lista) {
            out.println(String.format("%-8s %-8s %-12s %-24s %s", e.transformerId, e.circuitId, e.estado,
                    e.ultimoEvento, Instant.ofEpochMilli(e.tsMedicion)));
        }
    }

    @Override
    public synchronized void mostrarAlertas(List<EstadoTransformador> alertas) {
        out.println("=== Ultimas alertas (" + alertas.size() + ") ===");
        for (EstadoTransformador a : alertas) {
            out.println(lineaAlerta(a));
        }
    }

    @Override
    public synchronized void mostrarResultadoBalance(ResultadoAnalitica r, List<ResumenMes> tabla) {
        out.println("=== Balance anual (corrida " + r.idCorrida + ", " + r.implementacion + ") ===");
        out.println("Duracion: " + r.duracionMs + " ms, trabajadores: " + r.trabajadores);
        out.println("Transformadores criticos (" + r.transformadoresCriticos.length + "): " + String.join(", ", r.transformadoresCriticos));
        out.println("Circuitos criticos (" + r.circuitosCriticos.length + "): " + String.join(", ", r.circuitosCriticos));
        out.println(String.format("%-4s %16s %16s %14s %9s %9s", "MES", "INYECTADA kWh", "MEDIDORES kWh", "PERDIDAS kWh", "PERD %", "CRITICOS"));
        for (ResumenMes m : tabla) {
            out.println(String.format("%-4d %16.2f %16.2f %14.2f %9.2f %9d", m.mes(), m.inyectadaKwh(), m.medidoresKwh(),
                    m.perdidasKwh(), m.porcentajePerdidas(), m.transformadoresCriticos()));
        }
    }

    // ---- avisos del modelo (hilo de ICE) ----

    @Override
    public synchronized void fotoAplicada(int transformadores) {
        out.println("[foto] " + transformadores + " transformadores cargados");
    }

    @Override
    public synchronized void alertaNueva(EstadoTransformador a) {
        out.println(lineaAlerta(a));
    }

    private static String lineaAlerta(EstadoTransformador a) {
        return "!! ALERTA " + a.estado + " " + a.transformerId + " (" + a.circuitId + ", " + a.zona + ") evento="
                + a.ultimoEvento + " " + Instant.ofEpochMilli(a.tsMedicion);
    }
}
