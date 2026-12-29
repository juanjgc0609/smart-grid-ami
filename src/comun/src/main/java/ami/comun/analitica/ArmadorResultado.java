package ami.comun.analitica;

import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import ami.comun.dominio.MapaTopologia;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Paso final comun a monolito y distribuida (el maestro lo usa al juntar los parciales):
 * clasifica, cruza con cuadrillas, consolida por circuito, detecta criticos y arma el SmartGrid.ResultadoAnalitica.
 */
public final class ArmadorResultado {
    private ArmadorResultado() { }

    /**
     * @param balances    balances por transformador y mes (sin clasificar); se modifican
     * @param cuadrillas  reportes de campo; null = no cruzar
     */
    public static ResultadoAnalitica armar(String idCorrida, String implementacion, int trabajadores,
                                           long duracionMs, List<BalanceTransformador> balances,
                                           List<ReporteCampo> cuadrillas, MapaTopologia mapa,
                                           ConfigAnalitica config) {
        List<BalanceTransformador> ordenados = new ArrayList<>(balances);
        ordenados.sort(Comparator.comparingInt((BalanceTransformador b) -> b.mes)
                .thenComparing(b -> b.transformerId));

        new ClasificadorPerdidas(config).aplicar(ordenados);
        if (cuadrillas != null) {
            CruceCuadrillas.asignar(ordenados, cuadrillas, mapa);
        }
        List<BalanceCircuito> circuitos = ConsolidadorCircuitos.consolidar(ordenados);
        DetectorCriticos detector = new DetectorCriticos(config);
        List<String> trCriticos = detector.transformadoresCriticos(ordenados);
        List<String> ciCriticos = detector.circuitosCriticos(ordenados, trCriticos);

        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = idCorrida;
        r.implementacion = implementacion;
        r.trabajadores = trabajadores;
        r.duracionMs = duracionMs;
        r.porTransformador = ordenados.toArray(new BalanceTransformador[0]);
        r.porCircuito = circuitos.toArray(new BalanceCircuito[0]);
        r.transformadoresCriticos = trCriticos.toArray(new String[0]);
        r.circuitosCriticos = ciCriticos.toArray(new String[0]);
        return r;
    }
}
