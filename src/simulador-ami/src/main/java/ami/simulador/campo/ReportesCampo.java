package ami.simulador.campo;

import SmartGrid.ReporteCampo;
import ami.simulador.canal.CanalEnvio;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;

/**
 * Cliente de C7 GestorReportesCampo (R1.3): arma el reporte de la cuadrilla y lo envia por el canal con
 * registrarReporte. Monolito: misma direccion que la ingesta. Distribuida: se localiza en el registro.
 * El identificador lleva la corrida y un consecutivo, asi que repetir el envio de un reporte no lo duplica
 * (el servidor hace upsert por idReporte).
 * fechaHora es la hora del hecho en el reloj simulado del transformador (la misma base que tsMedicion de las lecturas,
 * como la lectura del TP); tsEmision es el reloj real, igual que en los datagramas.
 */
public final class ReportesCampo {
    public static final String ESTADO_INICIAL = "REGISTRADO";

    private final String idCorrida;
    private final CanalEnvio canal;
    private final ToLongFunction<String> tsSimulado;
    private final LongSupplier relojMs;
    private final AtomicLong consecutivo = new AtomicLong();

    /** @param tsSimulado hora simulada de un transformador (por su id) */
    public ReportesCampo(String idCorrida, CanalEnvio canal, ToLongFunction<String> tsSimulado) {
        this(idCorrida, canal, tsSimulado, System::currentTimeMillis);
    }

    public ReportesCampo(String idCorrida, CanalEnvio canal, ToLongFunction<String> tsSimulado, LongSupplier relojMs) {
        this.idCorrida = idCorrida;
        this.canal = canal;
        this.tsSimulado = tsSimulado;
        this.relojMs = relojMs;
    }

    public ReporteCampo armar(String tecnicoId, String transformerId, String meterId, CatalogoReportesCampo.Tipo tipo) {
        return new ReporteCampo("REP-" + idCorrida + "-" + consecutivo.incrementAndGet(),
                tsSimulado.applyAsLong(transformerId), tecnicoId, transformerId, meterId, tipo.descripcion(),
                tipo.prioridad(), ESTADO_INICIAL, relojMs.getAsLong());
    }

    /** Envia el reporte; devuelve el texto que muestra la terminal. */
    public String enviar(ReporteCampo r) {
        return canal.registrarReporte(r)
                ? "Reporte " + r.idReporte + " registrado: " + r.tipoEvento + " en " + r.transformerId + " (prioridad " + r.prioridad + ")."
                : "Reporte " + r.idReporte + " NO registrado: GestorReportesCampo no respondio; vuelva a intentarlo.";
    }
}
