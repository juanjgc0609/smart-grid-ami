package ami.simulador.campo;

import SmartGrid.ReporteCampo;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.inyeccion.InyectorEventos;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Valida contra los dispositivos seleccionados; reutiliza los inyectores de los emisores. */
public final class ControlCampo {
    private final Map<String, InyectorEventos> medidores;
    private final Map<String, String> macros;
    private final java.util.Set<String> terminales;   // ids TP-xx (tambien estan en "medidores" con su inyector)
    private final CodigosEvento codigos;
    private final BooleanSupplier detenido;
    private final Supplier<String> estado;
    private final Runnable salir;
    private final ReportesCampo reportes;      // cliente de GestorReportesCampo; null si no hay destino

    public ControlCampo(Map<String, InyectorEventos> medidores, Map<String, String> macros,
                        CodigosEvento codigos, BooleanSupplier detenido, Supplier<String> estado, Runnable salir) {
        this(medidores, macros, java.util.Set.of(), codigos, detenido, estado, salir);
    }

    /** "terminales" son los ids TP-xx; su inyector tambien va en "medidores". */
    public ControlCampo(Map<String, InyectorEventos> medidores, Map<String, String> macros,
                        java.util.Set<String> terminales, CodigosEvento codigos, BooleanSupplier detenido,
                        Supplier<String> estado, Runnable salir) {
        this(medidores, macros, terminales, codigos, detenido, estado, salir, null);
    }

    /** Con "reportes" la terminal tambien envia los reportes de la cuadrilla a C7 (R1.3). */
    public ControlCampo(Map<String, InyectorEventos> medidores, Map<String, String> macros,
                        java.util.Set<String> terminales, CodigosEvento codigos, BooleanSupplier detenido,
                        Supplier<String> estado, Runnable salir, ReportesCampo reportes) {
        this.reportes = reportes;
        this.terminales = java.util.Set.copyOf(terminales);
        this.medidores = Map.copyOf(medidores);
        this.macros = Map.copyOf(macros);
        this.codigos = codigos;
        this.detenido = detenido;
        this.estado = estado;
        this.salir = salir;
    }

    public String ejecutar(ComandoCampo comando) {
        if (detenido.getAsBoolean()) return "La corrida esta detenida.";
        return switch (comando.tipo()) {
            case AYUDA -> ComandoCampo.AYUDA;
            case CODIGOS -> "Codigos criticos (entrega confiable): " + codigos.codigosCriticos()
                    + " | alertas (lote normal): " + alertas();
            case ESTADO -> estado.get() + " solicitudes_terminal_pendientes=" + pendientes();
            case SALIR -> {
                salir.run();
                yield "Apagado ordenado solicitado.";
            }
            case MEDIDOR, TRANSFORMADOR, TERMINAL -> inyectar(comando);
            case REPORTES -> "Eventos de campo: " + CatalogoReportesCampo.menu();
            case REPORTAR -> reportar(comando);
        };
    }

    /** R1.3: el tecnico reporta un evento operativo del menu sobre un transformador de la seleccion. */
    private String reportar(ComandoCampo comando) {
        if (reportes == null) return "Los reportes de campo no estan disponibles en esta corrida.";
        CatalogoReportesCampo.Tipo tipo = CatalogoReportesCampo.porNumero(comando.codigo());
        String macro = macros.get(comando.destino());
        if (macro == null) throw new IllegalArgumentException("Transformador inexistente o fuera de seleccion: " + comando.destino());
        ReporteCampo r = reportes.armar(comando.tecnico(), comando.destino(), macro, tipo);
        return reportes.enviar(r);
    }

    private String inyectar(ComandoCampo comando) {
        if (!InyectorEventos.inyectable(codigos, comando.codigo()))
            throw new IllegalArgumentException("Codigo desconocido o NORMAL: " + comando.codigo() + ". Consulte codigos.");
        String id = comando.destino();
        if (comando.tipo() == ComandoCampo.Tipo.TRANSFORMADOR) {
            id = macros.get(id);
            if (id == null) throw new IllegalArgumentException("Transformador inexistente o fuera de seleccion: " + comando.destino());
        }
        InyectorEventos inyector = medidores.get(id);
        boolean esTerminal = terminales.contains(id);
        if (comando.tipo() == ComandoCampo.Tipo.TERMINAL && !esTerminal)
            throw new IllegalArgumentException("Terminal inexistente (vea Simulador.TerminalesCampo): " + id);
        if (inyector == null) throw new IllegalArgumentException("Medidor inexistente o fuera de seleccion: " + id);
        if (comando.tipo() == ComandoCampo.Tipo.MEDIDOR && esTerminal)
            throw new IllegalArgumentException(id + " es un terminal: use inyectar terminal.");
        inyector.solicitarTerminal(id, comando.codigo());
        return "Solicitud encolada para " + id + ": " + comando.codigo()
                + "; se inyectara en su proxima lectura NORMAL (INYECTADO_TERMINAL).";
    }

    // CodigosEvento no lista sus codigos no criticos: se consultan los dos de la especificacion.
    private static final java.util.List<String> ALERTAS_CONOCIDAS = java.util.List.of("VOLTAGE_SAG", "OVERLOAD");

    /** Codigos de alerta inyectables (no criticos), ordenados. */
    private java.util.List<String> alertas() {
        return ALERTAS_CONOCIDAS.stream().filter(c -> InyectorEventos.inyectable(codigos, c) && !codigos.categoriaDe(c).esCritico)
                .sorted().toList();
    }

    private int pendientes() {
        return medidores.values().stream().distinct().mapToInt(InyectorEventos::pendientesTerminal).sum();
    }
}
