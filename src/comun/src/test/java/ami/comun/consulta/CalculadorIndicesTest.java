package ami.comun.consulta;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.BalanceTransformador;
import SmartGrid.Circuito;
import SmartGrid.ConsumoMensual;
import SmartGrid.ErrorAmi;
import SmartGrid.EventoRed;
import SmartGrid.IndiceCalidad;
import SmartGrid.Medidor;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.analitica.ClasificadorPerdidas;
import ami.comun.dominio.MapaTopologia;
import ami.comun.persistencia.RepositorioMemoria;
import ami.comun.util.Tiempo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** R14: formulas de los indices de calidad y del historial, sobre un repositorio en memoria. */
class CalculadorIndicesTest {

    private static final String CORRIDA = "c1";
    private RepositorioMemoria repo;
    private MapaTopologia mapa;

    /** Z1 tiene T1 y T2; Z2 tiene T3. */
    @BeforeEach
    void preparar() throws Exception {
        Circuito c1 = new Circuito("C1", "Circuito 1", "S1", "Z1", 13.2);
        Circuito c2 = new Circuito("C2", "Circuito 2", "S1", "Z2", 13.2);
        Transformador t1 = new Transformador("T1", "C1", "MM1", 100, 0, 0, "b");
        Transformador t2 = new Transformador("T2", "C1", "MM2", 100, 0, 0, "b");
        Transformador t3 = new Transformador("T3", "C2", "MM3", 100, 0, 0, "b");
        Topologia t = new Topologia(new Circuito[] {c1, c2}, new Transformador[] {t1, t2, t3}, new Medidor[0]);
        repo = new RepositorioMemoria();
        repo.cargarTopologia(t);
        mapa = new MapaTopologia(t);
    }

    private static BalanceTransformador balance(String tr, String circuito, int mes, double inyectada,
                                                double medidores, String clasificacion) {
        return new BalanceTransformador(tr, circuito, mes, inyectada, medidores, inyectada - medidores,
                inyectada == 0 ? 0 : 100 * (inyectada - medidores) / inyectada, clasificacion, 8, 10, 0);
    }

    private void guardarCorrida(String id, BalanceTransformador... balances) throws Exception {
        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = id;
        r.porTransformador = balances;
        repo.guardarResultado(r);
    }

    private EventoRed evento(String medidor, String transformador, int mes, int dia, String codigo) {
        long ts = Tiempo.epochMs(2025, mes, dia, 10, 0, 0);
        return new EventoRed(medidor, transformador, ts, codigo, "X", 1, null, 0);
    }

    private void datosBase() throws Exception {
        guardarCorrida(CORRIDA,
                balance("T1", "C1", 1, 1000, 900, ClasificadorPerdidas.ALTO_RIESGO),
                balance("T2", "C1", 1, 1000, 950, ClasificadorPerdidas.NORMAL),
                balance("T1", "C1", 2, 500, 500, ClasificadorPerdidas.NORMAL),
                balance("T3", "C2", 1, 2000, 1000, ClasificadorPerdidas.ALTO_RIESGO));
    }

    @Test
    void calculaEnergiaPorcentajeYAltoRiesgoSoloDeLaZona() throws Exception {
        datosBase();
        CalculadorIndices calculador = new CalculadorIndices(repo, mapa, null);
        IndiceCalidad[] indices = calculador.indices("Z1", 1, 12);
        assertEquals(2, indices.length);                          // meses 1 y 2, ordenados
        IndiceCalidad enero = indices[0];
        assertEquals("Z1", enero.zona);
        assertEquals(1, enero.mes);
        assertEquals(2000.0, enero.energiaInyectadaKwh, 1e-9);    // T1 + T2, sin T3
        assertEquals(1850.0, enero.energiaMedidoresKwh, 1e-9);
        assertEquals(7.5, enero.porcentajePerdidas, 1e-9);        // 100 * (2000 - 1850) / 2000
        assertEquals(1, enero.transformadoresAltoRiesgo);
        assertEquals(2, indices[1].mes);
        assertEquals(0.0, indices[1].porcentajePerdidas, 1e-9);
    }

    @Test
    void energiaInyectadaCeroDaPorcentajeCero() throws Exception {
        guardarCorrida(CORRIDA, balance("T1", "C1", 3, 0, 0, ClasificadorPerdidas.SIN_DATOS));
        IndiceCalidad[] indices = new CalculadorIndices(repo, mapa, null).indices("Z1", 1, 12);
        assertEquals(1, indices.length);
        assertEquals(0.0, indices[0].porcentajePerdidas, 0.0);
        assertEquals(0, indices[0].transformadoresAltoRiesgo);
    }

    @Test
    void duplicadoDeLastGaspNoSumaYSoloCuentaLaZona() throws Exception {
        datosBase();
        repo.guardarEventos("op", new EventoRed[] {
                evento("SM1", "T1", 1, 5, "LAST_GASP"),
                evento("SM1", "T1", 1, 5, "LAST_GASP"),          // duplicado exacto (Reliable Messaging): no suma
                evento("SM2", "T2", 1, 6, "LAST_GASP"),
                evento("SM1", "T1", 1, 7, "VOLTAGE_SAG"),
                evento("SM3", "T3", 1, 5, "LAST_GASP"),          // otra zona: no suma
                evento("SM1", "T1", 2, 9, "LAST_GASP")});
        IndiceCalidad[] indices = new CalculadorIndices(repo, mapa, null).indices("Z1", 1, 12);
        assertEquals(2, indices[0].eventosCorte);
        assertEquals(1, indices[0].eventosHundimiento);
        assertEquals(1, indices[1].eventosCorte);
        assertEquals(0, indices[1].eventosHundimiento);
    }

    @Test
    void mesSinDatosDevuelveSecuenciaVacia() throws Exception {
        datosBase();
        CalculadorIndices calculador = new CalculadorIndices(repo, mapa, null);
        assertEquals(0, calculador.indices("Z1", 5, 6).length);
        assertEquals(0, calculador.historial("Z1", 5, 6).length);
        assertEquals(0, calculador.indices("ZONA-INEXISTENTE", 1, 12).length);
    }

    @Test
    void rangoInvalidoLanzaErrorAmi() throws Exception {
        datosBase();
        CalculadorIndices calculador = new CalculadorIndices(repo, mapa, null);
        assertEquals("rango de meses invalido", assertThrows(ErrorAmi.class, () -> calculador.indices("Z1", 0, 5)).razon);
        assertThrows(ErrorAmi.class, () -> calculador.indices("Z1", 1, 13));
        assertThrows(ErrorAmi.class, () -> calculador.indices("Z1", 6, 3));
        assertThrows(ErrorAmi.class, () -> calculador.historial("Z1", 6, 3));
    }

    @Test
    void sinCorridaPublicadaLanzaErrorAmi() {
        CalculadorIndices calculador = new CalculadorIndices(repo, mapa, null);
        ErrorAmi e = assertThrows(ErrorAmi.class, () -> calculador.indices("Z1", 1, 12));
        assertEquals("no hay corrida de analitica publicada", e.razon);
    }

    @Test
    void corridaFijaTienePrioridadSobreLaUltima() throws Exception {
        guardarCorrida("vieja", balance("T1", "C1", 1, 100, 90, ClasificadorPerdidas.NORMAL));
        guardarCorrida("nueva", balance("T1", "C1", 1, 200, 180, ClasificadorPerdidas.NORMAL));
        assertEquals(200.0, new CalculadorIndices(repo, mapa, null).indices("Z1", 1, 12)[0].energiaInyectadaKwh, 1e-9);
        assertEquals(100.0, new CalculadorIndices(repo, mapa, "vieja").indices("Z1", 1, 12)[0].energiaInyectadaKwh, 1e-9);
    }

    @Test
    void historialTraeUnRegistroPorTransformadorYMesDeLaZona() throws Exception {
        datosBase();
        ConsumoMensual[] historial = new CalculadorIndices(repo, mapa, null).historial("Z1", 1, 1);
        assertEquals(2, historial.length);                        // T1 y T2 en enero; T3 es de Z2
        assertEquals("T1", historial[0].transformerId);
        assertEquals(900.0, historial[0].energiaKwh, 1e-9);
        assertEquals(8, historial[0].medidoresConDatos);
        assertEquals(10, historial[0].medidoresEsperados);
    }

    @Test
    void topologiaVaciaDaErrorYNoSeGuardaEnCache() throws Exception {
        RepositorioMemoria otro = new RepositorioMemoria();          // sin topologia cargada
        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = "c1";
        r.porTransformador = new BalanceTransformador[] {balance("T1", "C1", 1, 100, 90, ClasificadorPerdidas.NORMAL)};
        otro.guardarResultado(r);
        CalculadorIndices calculador = new CalculadorIndices(otro, null, null);
        ErrorAmi e = assertThrows(ErrorAmi.class, () -> calculador.indices("Z1", 1, 12));
        assertEquals("topologia no cargada", e.razon);
        otro.cargarTopologia(repo.obtenerTopologia());               // ahora la topologia ya esta
        assertEquals(1, calculador.indices("Z1", 1, 12).length);
    }

    @Test
    void corridaPublicadaInexistenteDaError() {
        CalculadorIndices calculador = new CalculadorIndices(repo, mapa, "no-existe");
        ErrorAmi e = assertThrows(ErrorAmi.class, () -> calculador.indices("Z1", 1, 12));
        assertEquals("la corrida publicada no existe o no tiene balances", e.razon);
    }

    @Test
    void paraTerceroOcultaElDetalleInterno() {
        assertEquals("consulta externa no disponible",
                CalculadorIndices.paraTercero(new ErrorAmi("Error de base de datos en contarEventos: tabla x")).razon);
        assertEquals("consulta externa no disponible", CalculadorIndices.paraTercero(new IllegalStateException("x")).razon);
        assertEquals("rango de meses invalido", CalculadorIndices.paraTercero(new ErrorConsulta("rango de meses invalido")).razon);
    }
}
