package ami.comun.consulta;

import SmartGrid.BalanceTransformador;
import SmartGrid.ConsumoMensual;
import SmartGrid.ErrorAmi;
import SmartGrid.IndiceCalidad;
import SmartGrid.Topologia;
import ami.comun.analitica.ClasificadorPerdidas;
import ami.comun.dominio.MapaTopologia;
import ami.comun.persistencia.RepositorioDatos;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * R14: calcula los indices de calidad y el historial de consumo que ve el tercero externo.
 * Los datos salen de una corrida de analitica ya guardada (balances por transformador y mes) y de
 * los eventos de red (cortes y hundimientos). No decide quien puede preguntar: eso lo hace
 * el Proxy de proteccion en acceso y, de nuevo, ConsultaExternaI.
 *
 * Corrida usada: la fija (Ami.CorridaPublicada) si se dio; si no, la ultima del repositorio.
 * Topologia: si el mapa es null se lee del repositorio la primera vez que hace falta (el servicio puede
 * arrancar antes de que se cargue la topologia).
 */
public final class CalculadorIndices {

    private static final String CODIGO_CORTE = "LAST_GASP";
    private static final String CODIGO_HUNDIMIENTO = "VOLTAGE_SAG";

    private final RepositorioDatos repo;
    private MapaTopologia mapa;                // protegido por this (se completa al primer uso si llego null)
    private final String corridaFija;          // null o vacio = usar la ultima corrida

    public CalculadorIndices(RepositorioDatos repo, MapaTopologia mapa, String corridaFija) {
        this.repo = repo;
        this.mapa = mapa;
        this.corridaFija = corridaFija;
    }

    private synchronized MapaTopologia mapa() throws ErrorAmi {
        if (mapa == null) {
            Topologia t = repo.obtenerTopologia();
            if (t == null || t.transformadores == null || t.transformadores.length == 0) {
                // No se guarda una topologia vacia: si no, toda consulta futura responderia "sin datos"
                throw new ErrorConsulta("topologia no cargada");
            }
            mapa = new MapaTopologia(t);
        }
        return mapa;
    }

    /**
     * Que ve el tercero ante un fallo: los ErrorConsulta (validacion propia) pasan con su mensaje; cualquier otro
     * error (base de datos, RuntimeException) se registra en System.err y se reemplaza por un mensaje generico,
     * para no filtrar nombres de tablas ni textos internos. Lo usan ConsultaExternaI y ConsultaExternaMonolito.
     */
    public static ErrorAmi paraTercero(Exception e) {
        if (e instanceof ErrorConsulta) {
            return new ErrorAmi(((ErrorAmi) e).razon);
        }
        System.err.println("[consulta-externa] fallo interno: " + e);
        return new ErrorAmi("consulta externa no disponible");
    }

    /** Un indice por cada mes del rango que tenga balances en la zona, ordenados por mes. */
    public IndiceCalidad[] indices(String zona, int mesDesde, int mesHasta) throws ErrorAmi {
        validarRango(mesDesde, mesHasta);
        List<BalanceTransformador> balances = balancesDeLaZona(zona, mesDesde, mesHasta);
        Map<Integer, Integer> cortes = eventosPorMes(CODIGO_CORTE, zona, mesDesde, mesHasta);
        Map<Integer, Integer> hundimientos = eventosPorMes(CODIGO_HUNDIMIENTO, zona, mesDesde, mesHasta);

        // Acumula por mes (TreeMap: salen ordenados)
        Map<Integer, double[]> energia = new TreeMap<>();       // [0] inyectada, [1] medidores
        Map<Integer, Integer> altoRiesgo = new TreeMap<>();
        for (BalanceTransformador b : balances) {
            double[] acumulado = energia.computeIfAbsent(b.mes, k -> new double[2]);
            acumulado[0] += b.energiaInyectadaKwh;
            acumulado[1] += b.energiaMedidoresKwh;
            altoRiesgo.merge(b.mes, ClasificadorPerdidas.esAltoRiesgo(b.clasificacion) ? 1 : 0, Integer::sum);
        }

        List<IndiceCalidad> salida = new ArrayList<>();
        for (Map.Entry<Integer, double[]> e : energia.entrySet()) {
            int mes = e.getKey();
            double inyectada = e.getValue()[0];
            double medidores = e.getValue()[1];
            double porcentaje = inyectada == 0 ? 0 : 100.0 * (inyectada - medidores) / inyectada;
            salida.add(new IndiceCalidad(zona, mes, inyectada, medidores, porcentaje, altoRiesgo.get(mes),
                    cortes.getOrDefault(mes, 0), hundimientos.getOrDefault(mes, 0)));
        }
        return salida.toArray(new IndiceCalidad[0]);
    }

    /** Un registro por transformador y mes de la zona dentro del rango. */
    public ConsumoMensual[] historial(String zona, int mesDesde, int mesHasta) throws ErrorAmi {
        validarRango(mesDesde, mesHasta);
        List<ConsumoMensual> salida = new ArrayList<>();
        for (BalanceTransformador b : balancesDeLaZona(zona, mesDesde, mesHasta)) {
            salida.add(new ConsumoMensual(b.transformerId, b.mes, b.energiaMedidoresKwh,
                    b.medidoresConDatos, b.medidoresEsperados));
        }
        return salida.toArray(new ConsumoMensual[0]);
    }

    private static void validarRango(int mesDesde, int mesHasta) throws ErrorAmi {
        if (mesDesde < 1 || mesHasta > 12 || mesDesde > mesHasta) {
            throw new ErrorConsulta("rango de meses invalido");
        }
    }

    private String corrida() throws ErrorAmi {
        String id = (corridaFija != null && !corridaFija.isEmpty()) ? corridaFija : repo.ultimaCorrida();
        if (id == null || id.isEmpty()) {
            throw new ErrorConsulta("no hay corrida de analitica publicada");
        }
        return id;
    }

    /** Balances de la corrida cuyo transformador es de la zona y cuyo mes esta en el rango. */
    private List<BalanceTransformador> balancesDeLaZona(String zona, int mesDesde, int mesHasta) throws ErrorAmi {
        List<BalanceTransformador> salida = new ArrayList<>();
        MapaTopologia mapaTopologia = mapa();                     // una sola lectura (antes del bucle)
        BalanceTransformador[] todos = repo.consultarBalance(corrida(), 0);
        if (todos.length == 0 && corridaFija != null && !corridaFija.isEmpty()) {
            throw new ErrorConsulta("la corrida publicada no existe o no tiene balances");
        }
        for (BalanceTransformador b : todos) {
            boolean enZona = zona.equals(mapaTopologia.zonaDe(b.transformerId));
            if (enZona && b.mes >= mesDesde && b.mes <= mesHasta) {
                salida.add(b);
            }
        }
        return salida;
    }

    /** Suma, por mes, los eventos de un codigo de los transformadores de la zona. */
    private Map<Integer, Integer> eventosPorMes(String codigo, String zona, int mesDesde, int mesHasta)
            throws ErrorAmi {
        Map<Integer, Integer> porMes = new TreeMap<>();
        MapaTopologia mapaTopologia = mapa();                     // una sola lectura (antes del bucle)
        for (Map.Entry<String, Integer> e : repo.contarEventos(codigo, mesDesde, mesHasta).entrySet()) {
            int separador = e.getKey().lastIndexOf('|');              // clave "transformerId|mes"
            String transformador = e.getKey().substring(0, separador);
            int mes = Integer.parseInt(e.getKey().substring(separador + 1));
            if (zona.equals(mapaTopologia.zonaDe(transformador))) {
                porMes.merge(mes, e.getValue(), Integer::sum);
            }
        }
        return porMes;
    }
}
