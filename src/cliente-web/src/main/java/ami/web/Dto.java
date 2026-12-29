package ami.web;

import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Sesion;
import ami.cliente.modelo.ResumenCircuito;
import ami.cliente.modelo.ResumenMes;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Lo que viaja en JSON. Los structs del Slice no se exponen tal cual: se copian a records inmutables.
public final class Dto {

    private Dto() {
    }

    public record Credenciales(String usuario, String clave) {
    }

    public record SesionWeb(String token, String usuario, String rol, List<String> zonas, String modo) {
        static SesionWeb de(String token, Sesion s, String modo) {
            return new SesionWeb(token, s.usuario, s.rol.name(), Arrays.asList(s.zonas), modo);
        }
    }

    public record Transformador(String transformerId, String circuitId, String zona, String estado,
                                String ultimoEvento, long tsMedicion) {
        static Transformador de(EstadoTransformador e) {
            return new Transformador(e.transformerId, e.circuitId, e.zona, e.estado.name(), e.ultimoEvento, e.tsMedicion);
        }

        static List<Transformador> de(List<EstadoTransformador> lista) {
            return lista.stream().map(Transformador::de).toList();
        }
    }

    public record Circuito(String zona, String circuitId, Map<String, Integer> porEstado, int total) {
        static Circuito de(ResumenCircuito r) {
            return new Circuito(r.zona(), r.circuitId(), nombres(r.porEstado()), r.total());
        }
    }

    // Lo que se empuja por SSE cada vez que el modelo cambia (y lo que devuelve GET /api/estado).
    public record Resumen(boolean hayFoto, int transformadores, Map<String, Integer> contadores,
                          List<Circuito> circuitos, long cambiosAplicados, boolean conectado, String aviso) {
    }

    public record Aviso(String tipo, String texto, long instante) {
    }

    public record Parametros(int mesDesde, int mesHasta, int trabajadores, List<String> transformadores) {
    }

    public record Mes(int mes, double inyectadaKwh, double medidoresKwh, double perdidasKwh,
                      double porcentajePerdidas, int transformadoresCriticos) {
        static Mes de(ResumenMes m) {
            return new Mes(m.mes(), m.inyectadaKwh(), m.medidoresKwh(), m.perdidasKwh(), m.porcentajePerdidas(),
                    m.transformadoresCriticos());
        }
    }

    public record BalanceCto(String circuitId, int mes, double inyectadaKwh, double medidoresKwh, double perdidasKwh,
                             double porcentajePerdidas, int transformadoresCriticos) {
        static BalanceCto de(BalanceCircuito c) {
            return new BalanceCto(c.circuitId, c.mes, c.energiaInyectadaKwh, c.energiaMedidoresKwh, c.perdidasKwh,
                    c.porcentajePerdidas, c.transformadoresCriticos);
        }
    }

    public record BalanceTrf(String transformerId, String circuitId, int mes, double inyectadaKwh,
                             double medidoresKwh, double perdidasKwh, double porcentajePerdidas, String clasificacion,
                             int medidoresConDatos, int medidoresEsperados, int eventosCampo) {
        static BalanceTrf de(BalanceTransformador b) {
            return new BalanceTrf(b.transformerId, b.circuitId, b.mes, b.energiaInyectadaKwh, b.energiaMedidoresKwh,
                    b.perdidasKwh, b.porcentajePerdidas, b.clasificacion, b.medidoresConDatos, b.medidoresEsperados,
                    b.eventosCampo);
        }

        static List<BalanceTrf> de(BalanceTransformador[] balances) {
            return balances == null ? List.of() : Arrays.stream(balances).map(BalanceTrf::de).toList();
        }
    }

    public record Resultado(String idCorrida, String implementacion, int trabajadores, long duracionMs,
                            List<Mes> meses, List<BalanceCto> circuitos, List<BalanceTrf> transformadores,
                            List<String> transformadoresCriticos, List<String> circuitosCriticos, long cpuMsTotal,
                            long memPicoMb, int tareasReasignadas, int filasSinCuadrar) {
        static Resultado de(ResultadoAnalitica r) {
            return new Resultado(r.idCorrida, r.implementacion, r.trabajadores, r.duracionMs,
                    ResumenMes.desde(r).stream().map(Mes::de).toList(),
                    r.porCircuito == null ? List.of() : Arrays.stream(r.porCircuito).map(BalanceCto::de).toList(),
                    BalanceTrf.de(r.porTransformador),
                    lista(r.transformadoresCriticos), lista(r.circuitosCriticos),
                    r.cpuMsTotal, r.memPicoMb, r.tareasReasignadas, r.filasSinCuadrar);
        }
    }

    public record Trabajo(String id, String estado, Parametros parametros, long inicio, long fin, String error,
                          Resultado resultado) {
    }

    public record Error(int estado, String error, String mensaje) {
    }

    static Map<String, Integer> nombres(Map<EstadoOperativo, Integer> m) {
        Map<String, Integer> r = new LinkedHashMap<>();
        for (EstadoOperativo e : EstadoOperativo.values()) {
            r.put(e.name(), m.getOrDefault(e, 0));
        }
        return r;
    }

    private static List<String> lista(String[] a) {
        return a == null ? List.of() : Arrays.asList(a);
    }
}
