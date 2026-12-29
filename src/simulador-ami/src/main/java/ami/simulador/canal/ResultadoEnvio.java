package ami.simulador.canal;

/**
 * Resultado de enviar un lote: cuantos datagramas iban, cuantos acepto el destino, si el envio fallo
 * (excepcion, lote descartado o confirmacion perdida) y cuanto tardo la llamada.
 * latenciaNs = -1 significa que no hubo llamada (el lote se descarto antes de enviarlo).
 */
public final class ResultadoEnvio {
    public final int enviadas;
    public final int aceptadas;
    public final boolean fallido;
    public final boolean perdidoSeguro;
    public final long latenciaNs;

    private ResultadoEnvio(int enviadas, int aceptadas, boolean fallido, long latenciaNs) {
        this.enviadas = enviadas;
        this.aceptadas = aceptadas;
        this.fallido = fallido;
        this.perdidoSeguro = fallido && latenciaNs < 0;
        this.latenciaNs = latenciaNs;
    }

    /** La llamada termino bien; el destino acepto "aceptadas" de "enviadas". */
    public static ResultadoEnvio exito(int enviadas, int aceptadas, long latenciaNs) {
        return new ResultadoEnvio(enviadas, aceptadas, false, latenciaNs);
    }

    /** Sin confirmacion; solo es perdido seguro si latenciaNs = -1 (no salio). */
    public static ResultadoEnvio fallo(int enviadas, long latenciaNs) {
        return new ResultadoEnvio(enviadas, 0, true, latenciaNs);
    }
}
