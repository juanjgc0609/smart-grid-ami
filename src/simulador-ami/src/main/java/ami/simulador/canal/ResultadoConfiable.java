package ami.simulador.canal;

/**
 * Resultado de entregar un lote de senales criticas por la ruta confiable.
 * idsConfirmados: los idMensaje que el receptor (RMD) confirmo; solo esos se pueden borrar de la bandeja de salida.
 * fallo: la llamada completa no se pudo hacer o fallo (corte, excepcion, ruta no soportada). Con fallo = false
 * puede haber menos confirmados que enviados (por ejemplo, se perdio el acuse de algunas): las demas se reintentan.
 */
public final class ResultadoConfiable {
    public final String[] idsConfirmados;
    public final boolean fallo;

    private ResultadoConfiable(String[] idsConfirmados, boolean fallo) {
        this.idsConfirmados = idsConfirmados;
        this.fallo = fallo;
    }

    /** La llamada se completo; el receptor confirmo estos ids. */
    public static ResultadoConfiable confirmados(String[] ids) {
        return new ResultadoConfiable(ids == null ? new String[0] : ids, false);
    }

    /** La llamada no se hizo o fallo: no hay ningun confirmado. */
    public static ResultadoConfiable fallido() {
        return new ResultadoConfiable(new String[0], true);
    }
}
