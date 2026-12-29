package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import java.util.List;

/** Pone la clasificacion (NORMAL / ALTO RIESGO / SIN DATOS DE MACROMEDIDOR) segun el porcentaje de perdidas y el umbral configurado. */
public final class ClasificadorPerdidas {
    /** Etiquetas exactamente iguales a las de balance_mensual_referencia.csv. */
    public static final String NORMAL = "NORMAL (Pérdidas técnicas operativas)";
    public static final String ALTO_RIESGO = "ALTO RIESGO (Pérdidas no técnicas / Fraude severo)";

    private final ConfigAnalitica config;

    public ClasificadorPerdidas(ConfigAnalitica config) {
        this.config = config;
    }

    /** Un macromedidor sin energia (E_macro menor o igual a 0) no permite calcular perdidas: no es NORMAL. */
    public static final String SIN_DATOS = "SIN DATOS DE MACROMEDIDOR";

    public String clasificar(double porcentajePerdidas) {
        return porcentajePerdidas >= config.umbralAltoRiesgoPct ? ALTO_RIESGO : NORMAL;
    }

    /** Si la energia inyectada es menor o igual a 0 devuelve SIN_DATOS; si no, clasifica por porcentaje. */
    public String clasificar(BalanceTransformador b) {
        return b.energiaInyectadaKwh <= 0 ? SIN_DATOS : clasificar(b.porcentajePerdidas);
    }

    public void aplicar(List<BalanceTransformador> balances) {
        for (BalanceTransformador b : balances) {
            b.clasificacion = clasificar(b);
        }
    }

    public static boolean esAltoRiesgo(String clasificacion) {
        return clasificacion != null && clasificacion.startsWith("ALTO RIESGO");
    }
}
