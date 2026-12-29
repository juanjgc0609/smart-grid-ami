package ami.comun.analitica;

/** Parametros de la analitica, compartidos por monolito y distribuida. Objeto inmutable. */
public final class ConfigAnalitica {
    /** [PENDIENTE: confirmar con el equipo] Porcentaje de perdidas desde el cual un balance es ALTO RIESGO. */
    public static final double UMBRAL_POR_DEFECTO = 10.0;
    /** [PENDIENTE: confirmar con el equipo] Meses consecutivos en ALTO RIESGO para declarar critico. */
    public static final int MESES_CRITICO_POR_DEFECTO = 3;

    public final double umbralAltoRiesgoPct;
    public final int mesesConsecutivosCritico;
    public final MetodoEnergia metodoEnergia;

    public ConfigAnalitica(double umbralAltoRiesgoPct, int mesesConsecutivosCritico, MetodoEnergia metodoEnergia) {
        this.umbralAltoRiesgoPct = umbralAltoRiesgoPct;
        this.mesesConsecutivosCritico = mesesConsecutivosCritico;
        this.metodoEnergia = metodoEnergia;
    }

    public static ConfigAnalitica porDefecto(MetodoEnergia metodo) {
        return new ConfigAnalitica(UMBRAL_POR_DEFECTO, MESES_CRITICO_POR_DEFECTO, metodo);
    }
}
