package ami.comun.persistencia;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import SmartGrid.Circuito;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.Medidor;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.SenalCritica;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import SmartGrid.UsuarioRegistrado;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integracion contra un PostgreSQL de pruebas (se omite si no estan las variables de entorno).
 * Cada prueba empieza con las filas TST-... borradas (BeforeEach) y usa ids fijos que empiezan por TST-:
 * no depende del orden de ejecucion ni de lo que dejaron las otras.
 */
class RepositorioJdbcIntegracionTest {

    private static final String CORRIDA = "TST-corrida";

    private static ConexionBD bd;
    private static RepositorioJdbc repo;

    @BeforeAll
    static void preparar() throws Exception {
        bd = BdPrueba.conexionOOmitir();
        BdPrueba.crearEsquema(bd);
        repo = new RepositorioJdbc(bd);
    }

    @AfterAll
    static void cerrar() throws Exception {
        if (repo != null) {
            repo.cerrar();
        }
        if (bd != null) {
            BdPrueba.limpiarPrueba(bd);
        }
    }

    @BeforeEach
    void limpiar() throws Exception {
        BdPrueba.limpiarPrueba(bd);
    }

    private static Lectura lectura(String medidor, long ts, String codigo) {
        // 2025-01-01 00:00:30 UTC = 1735689630000
        return new Lectura(medidor, "TST-T1", 1735689630000L + ts, 119.5, 0.8, 100.0 + ts, codigo, System.currentTimeMillis());
    }

    private static SenalCritica senal(String idCorrida, long seq, String origen, String codigo) {
        return new SenalCritica(idCorrida + "-" + origen + "-" + seq, origen, seq, lectura("TST-SM1", seq, codigo));
    }

    private static EventoRed evento(SenalCritica s) {
        return new EventoRed(s.lectura.meterId, s.lectura.transformerId, s.lectura.tsMedicion, s.lectura.codigoEvento,
                "CORTE", 1, s.idMensaje, 7L);
    }

    private static long contar(String sql) throws Exception {
        return BdPrueba.contar(bd, sql);
    }

    private static Topologia topologiaPrueba() {
        return new Topologia(
                new Circuito[] {new Circuito("TST-MT", "Circuito de prueba", "TST-SUB", "Zona de prueba", 13.2)},
                new Transformador[] {new Transformador("TST-T1", "TST-MT", "TST-MACRO-T1", 75.0, 3.4, -76.5, "Barrio")},
                new Medidor[] {new Medidor("TST-SM1", "TST-T1", "Residencial", 3.4, -76.5, 2),
                    new Medidor("TST-SM2", "TST-T1", "Comercial", 3.4, -76.5, 3)});
    }

    @Test
    void topologiaIdaYVuelta() throws Exception {
        repo.cargarTopologia(topologiaPrueba());
        repo.cargarTopologia(topologiaPrueba()); // idempotente
        Topologia leida = repo.obtenerTopologia();
        assertTrue(java.util.Arrays.stream(leida.circuitos).anyMatch(c -> c.circuitId.equals("TST-MT")));
        assertEquals(2, java.util.Arrays.stream(leida.medidores).filter(m -> m.transformerId.equals("TST-T1")).count());
    }

    @Test
    void guardaLecturasPorLoteYEventos() throws Exception {
        Lectura[] lote = {lectura("TST-SM1", 0, "NORMAL"), lectura("TST-SM1", 30000, "VOLTAGE_SAG"),
            lectura("TST-SM2", 0, "NORMAL")};
        repo.guardarLecturas(CORRIDA, lote);
        assertEquals(3, contar("SELECT count(*) FROM telemetria.lectura WHERE id_corrida = '" + CORRIDA + "'"));
        // ts_persistido lo pone la BD
        assertEquals(3, contar("SELECT count(*) FROM telemetria.lectura WHERE id_corrida = '" + CORRIDA
                + "' AND ts_persistido IS NOT NULL"));

        repo.guardarEventos(CORRIDA, new EventoRed[] {
            new EventoRed("TST-SM1", "TST-T1", 1735689660000L, "VOLTAGE_SAG", "CAIDA_TENSION", 3, "", 5L),
            new EventoRed("TST-SM2", "TST-T1", 1735689660000L, "LAST_GASP", "CORTE", 1, CORRIDA + "-1", 6L)});
        assertEquals(2, contar("SELECT count(*) FROM telemetria.evento WHERE id_corrida = '" + CORRIDA + "'"));
        // el evento sin idMensaje se guarda con NULL
        assertEquals(1, contar("SELECT count(*) FROM telemetria.evento WHERE id_corrida = '" + CORRIDA
                + "' AND id_mensaje IS NULL"));
    }

    @Test
    void bandejaDeEntradaEsIdempotente() throws Exception {
        SenalCritica s = senal(CORRIDA, 7, "ORG", "LAST_GASP");
        SenalCritica s2 = senal(CORRIDA, 8, "ORG", "LAST_GASP");
        String id = s.idMensaje;
        String id2 = s2.idMensaje;
        // primera vez: los dos quedan pendientes
        assertArrayEquals(new String[] {id, id2}, repo.registrarEnBandeja(CORRIDA, new SenalCritica[] {s, s2}));
        // reintento antes de procesar: siguen pendientes (el emisor pudo caerse entre insertar y encolar)
        assertArrayEquals(new String[] {id, id2}, repo.registrarEnBandeja(CORRIDA, new SenalCritica[] {s, s2}));
        assertEquals(1, contar("SELECT count(*) FROM telemetria.inbox_mensaje WHERE id_mensaje = '" + id + "'"));

        boolean pendiente = false;
        for (SenalCritica p : repo.pendientesBandeja(100000)) {
            if (p.idMensaje.equals(id)) {
                pendiente = true;
                assertEquals(s.lectura, p.lectura);
                assertEquals(7, p.seq);
            }
        }
        assertTrue(pendiente);

        repo.marcarProcesadas(new String[] {id});
        repo.marcarProcesadas(new String[] {id});            // idempotente
        // ya procesado: un duplicado no vuelve a ser pendiente; el otro si
        assertArrayEquals(new String[] {id2}, repo.registrarEnBandeja(CORRIDA, new SenalCritica[] {s, s2}));
        for (SenalCritica p : repo.pendientesBandeja(100000)) {
            assertTrue(!p.idMensaje.equals(id), "el mensaje procesado no debe volver como pendiente");
        }
        assertEquals(0, repo.pendientesBandeja(0).length);
    }

    @Test
    void unaSenalInvalidaNoBloqueaLasValidas() throws Exception {
        SenalCritica buena1 = senal(CORRIDA, 1, "ORG", "LAST_GASP");
        SenalCritica buena2 = senal(CORRIDA, 2, "ORG", "TAMPER");
        SenalCritica conSeparador = new SenalCritica(CORRIDA + "-ORG-3", "ORG", 3,
                new Lectura("TST|SM1", "TST-T1", 1735689630000L, 1, 1, 1, "LAST_GASP", 1));
        SenalCritica sinLectura = new SenalCritica(CORRIDA + "-ORG-4", "ORG", 4, null);
        String[] pendientes = repo.registrarEnBandeja(CORRIDA,
                new SenalCritica[] {buena1, conSeparador, sinLectura, buena2});
        assertArrayEquals(new String[] {buena1.idMensaje, buena2.idMensaje}, pendientes);
        assertEquals(2, contar("SELECT count(*) FROM telemetria.inbox_mensaje WHERE id_corrida = '" + CORRIDA + "'"));
    }

    @Test
    void guardarEventosCriticosEsIdempotentePorIdMensaje() throws Exception {
        SenalCritica s1 = senal(CORRIDA, 1, "ORG", "LAST_GASP");
        SenalCritica s2 = senal(CORRIDA, 2, "ORG", "TAMPER");
        repo.registrarEnBandeja(CORRIDA, new SenalCritica[] {s1, s2});
        EventoRed[] eventos = {evento(s1), evento(s2)};
        String[] ids = {s1.idMensaje, s2.idMensaje};

        assertEquals(2, repo.guardarEventosCriticos(CORRIDA, eventos, ids));
        assertEquals(2, contar("SELECT count(*) FROM telemetria.evento WHERE id_corrida = '" + CORRIDA + "'"));
        assertEquals(2, contar("SELECT count(*) FROM telemetria.inbox_mensaje WHERE id_corrida = '" + CORRIDA
                + "' AND estado = 'PROCESADO'"));

        // reprocesar el mismo lote (el RMD se cayo despues del commit): no inserta nada mas
        assertEquals(0, repo.guardarEventosCriticos(CORRIDA, eventos, ids));
        assertEquals(2, contar("SELECT count(*) FROM telemetria.evento WHERE id_corrida = '" + CORRIDA + "'"));
        assertEquals(0, contar("SELECT count(*) FROM telemetria.evento WHERE id_corrida = '" + CORRIDA
                + "' AND id_mensaje IN (SELECT id_mensaje FROM telemetria.evento WHERE id_corrida = '" + CORRIDA
                + "' GROUP BY id_mensaje HAVING count(*) > 1)"));
    }

    @Test
    void guardarEventosCriticosSoloInsertaLosQueSiguenPendientes() throws Exception {
        SenalCritica s3 = senal(CORRIDA, 3, "ORG", "LAST_GASP");
        SenalCritica s4 = senal(CORRIDA, 4, "ORG", "TAMPER");
        SenalCritica noRegistrada = senal(CORRIDA, 5, "ORG", "LAST_GASP");   // nunca llego a la bandeja
        repo.registrarEnBandeja(CORRIDA, new SenalCritica[] {s3, s4});
        repo.marcarProcesadas(new String[] {s3.idMensaje});                    // s3 ya se proceso antes

        int n = repo.guardarEventosCriticos(CORRIDA, new EventoRed[] {evento(s3), evento(s4), evento(noRegistrada)},
                new String[] {s3.idMensaje, s4.idMensaje, noRegistrada.idMensaje});
        assertEquals(1, n);
        assertEquals(1, contar("SELECT count(*) FROM telemetria.evento WHERE id_mensaje = '" + s4.idMensaje + "'"));
        assertEquals(0, contar("SELECT count(*) FROM telemetria.evento WHERE id_mensaje = '" + s3.idMensaje + "'"));
        assertEquals(0, contar("SELECT count(*) FROM telemetria.evento WHERE id_mensaje = '" + noRegistrada.idMensaje + "'"));
    }

    @Test
    void guardarEventosCriticosRechazaEventosSinIdMensaje() throws Exception {
        EventoRed sinId = new EventoRed("TST-SM1", "TST-T1", 1735689630000L, "LAST_GASP", "CORTE", 1, "", 1L);
        assertThrows(ErrorAmi.class, () -> repo.guardarEventosCriticos(CORRIDA, new EventoRed[] {sinId}, new String[] {"x"}));
    }

    @Test
    void pendientesBandejaVienenOrdenadosPorOrigenYSecuencia() throws Exception {
        // un solo lote: todos comparten recibido_en, asi que el orden lo decide (origen_id, seq)
        SenalCritica a3 = senal(CORRIDA, 3, "ORG-A", "LAST_GASP");
        SenalCritica a1 = senal(CORRIDA, 1, "ORG-A", "LAST_GASP");
        SenalCritica b2 = senal(CORRIDA, 2, "ORG-B", "LAST_GASP");
        SenalCritica a2 = senal(CORRIDA, 2, "ORG-A", "LAST_GASP");
        repo.registrarEnBandeja(CORRIDA, new SenalCritica[] {a3, b2, a1, a2});

        List<String> propios = new ArrayList<>();
        for (SenalCritica p : repo.pendientesBandeja(100000)) {
            if (p.idMensaje.startsWith(CORRIDA + "-")) {
                propios.add(p.idMensaje);
            }
        }
        assertEquals(List.of(a1.idMensaje, a2.idMensaje, a3.idMensaje, b2.idMensaje), propios);
        assertEquals(0, repo.pendientesBandeja(0).length);

        // procesados dejan de ser pendientes
        repo.marcarProcesadas(new String[] {a1.idMensaje, a2.idMensaje, a3.idMensaje, b2.idMensaje});
        for (SenalCritica p : repo.pendientesBandeja(100000)) {
            assertTrue(!p.idMensaje.startsWith(CORRIDA + "-"));
        }
    }

    @Test
    void estadosYReportesSonUpsert() throws Exception {
        String t = "TST-EST";
        repo.guardarEstados(new EstadoTransformador[] {
            new EstadoTransformador(t, "TST-MT", "Zona", EstadoOperativo.Alerta, "OVERLOAD", 1L, 2L)});
        repo.guardarEstados(new EstadoTransformador[] {
            new EstadoTransformador(t, "TST-MT", "Zona", EstadoOperativo.SinServicio, "LAST_GASP", 3L, 4L)});
        assertEquals(1, contar("SELECT count(*) FROM telemetria.estado_transformador WHERE transformer_id = '" + t + "'"));
        assertEquals(1, contar("SELECT count(*) FROM telemetria.estado_transformador WHERE transformer_id = '"
                + t + "' AND estado = 'SinServicio'"));
        boolean recuperado = false;
        for (EstadoTransformador r : repo.obtenerEstados()) {
            if (t.equals(r.transformerId)) {
                recuperado = true;
                assertEquals(EstadoOperativo.SinServicio, r.estado);
                assertEquals(3L, r.tsMedicion);
                assertEquals(4L, r.tsEmisionOrigen);
            }
        }
        assertTrue(recuperado, "obtenerEstados devuelve lo guardado");

        String rep = "TST-REP";
        ReporteCampo r = new ReporteCampo(rep, 1735689630000L, "CUAD-01", "TST-T1", "TST-SM1", "fusible", "Alta", "ABIERTO", 1L);
        repo.guardarReporte(r);
        r.estadoAtencion = "NORMALIZADO";
        repo.guardarReporte(r);
        assertEquals(1, contar("SELECT count(*) FROM telemetria.reporte_campo WHERE id_reporte = '"
                + rep + "' AND estado_atencion = 'NORMALIZADO'"));
        assertEquals(1, contar("SELECT count(*) FROM telemetria.reporte_campo WHERE id_reporte = '" + rep + "'"));
    }

    private static ResultadoAnalitica resultado(String corrida, BalanceTransformador[] balances, BalanceCircuito[] circuitos) {
        return new ResultadoAnalitica(corrida, "monolito", 1, 1234L, balances, circuitos,
                new String[] {"TST-T1"}, new String[0], 5L, 64L, 0, 1, "meses 1-2", "n/d");
    }

    private static BalanceTransformador balance(int mes, double inyectada, double medidores, String clase) {
        return new BalanceTransformador("TST-T1", "TST-MT", mes, inyectada, medidores, inyectada - medidores,
                (inyectada - medidores) / inyectada * 100.0, clase, 2, 2, 0);
    }

    @Test
    void guardarResultadoSeVuelveAGuardarSinDuplicarNiDejarBasura() throws Exception {
        String corrida = "TST-anal-1";
        BalanceCircuito c1 = new BalanceCircuito("TST-MT", 1, 1000.0, 960.0, 40.0, 4.0, 0);
        ResultadoAnalitica dos = resultado(corrida,
                new BalanceTransformador[] {balance(1, 1000.0, 960.0, "NORMAL"), balance(2, 1000.0, 700.0, "ALTO RIESGO")},
                new BalanceCircuito[] {c1});
        repo.guardarResultado(dos, 1735689600000L);          // inicio real: 2025-01-01 00:00:00 UTC

        assertEquals(1, contar("SELECT count(*) FROM telemetria.corrida_analitica WHERE id_corrida = '" + corrida + "'"));
        assertEquals(2, contar("SELECT count(*) FROM telemetria.balance_transformador WHERE id_corrida = '" + corrida + "'"));
        assertEquals(1, contar("SELECT count(*) FROM telemetria.balance_circuito WHERE id_corrida = '" + corrida + "'"));
        // inicio guardado tal cual lo paso quien midio, y fin = inicio + duracion
        assertEquals(1, contar("SELECT count(*) FROM telemetria.corrida_analitica WHERE id_corrida = '" + corrida
                + "' AND inicio = timestamp '2025-01-01 00:00:00' AND fin = timestamp '2025-01-01 00:00:01.234'"));
        assertEquals(2, repo.consultarBalance(corrida, 0).length);
        BalanceTransformador[] mes2 = repo.consultarBalance(corrida, 2);
        assertEquals(1, mes2.length);
        assertEquals("ALTO RIESGO", mes2[0].clasificacion);
        assertEquals(300.0, mes2[0].perdidasKwh, 1e-9);

        // re-guardar la MISMA corrida con menos filas: los balances anteriores se reemplazan, no se acumulan
        ResultadoAnalitica uno = resultado(corrida,
                new BalanceTransformador[] {balance(1, 1000.0, 950.0, "NORMAL")}, new BalanceCircuito[0]);
        repo.guardarResultado(uno);
        assertEquals(1, contar("SELECT count(*) FROM telemetria.corrida_analitica WHERE id_corrida = '" + corrida + "'"));
        assertEquals(1, contar("SELECT count(*) FROM telemetria.balance_transformador WHERE id_corrida = '" + corrida + "'"));
        assertEquals(0, contar("SELECT count(*) FROM telemetria.balance_circuito WHERE id_corrida = '" + corrida + "'"));
        assertEquals(950.0, repo.consultarBalance(corrida, 1)[0].energiaMedidoresKwh, 1e-9);
    }

    @Test
    void guardarResultadoHaceRollbackSiUnaFilaFalla() throws Exception {
        String corrida = "TST-anal-2";
        // 1) corrida nueva con una fila invalida (transformer_id nulo viola NOT NULL): no queda nada, ni la corrida
        BalanceTransformador mala = balance(2, 1000.0, 700.0, "ALTO RIESGO");
        mala.transformerId = null;
        ResultadoAnalitica conError = resultado(corrida,
                new BalanceTransformador[] {balance(1, 1000.0, 960.0, "NORMAL"), mala}, new BalanceCircuito[0]);
        assertThrows(ErrorAmi.class, () -> repo.guardarResultado(conError));
        assertEquals(0, contar("SELECT count(*) FROM telemetria.corrida_analitica WHERE id_corrida = '" + corrida + "'"));
        assertEquals(0, contar("SELECT count(*) FROM telemetria.balance_transformador WHERE id_corrida = '" + corrida + "'"));

        // 2) corrida buena guardada; un re-guardado que falla NO destruye lo anterior (el DELETE se revierte)
        repo.guardarResultado(resultado(corrida,
                new BalanceTransformador[] {balance(1, 1000.0, 960.0, "NORMAL")}, new BalanceCircuito[0]));
        assertThrows(ErrorAmi.class, () -> repo.guardarResultado(conError));
        assertEquals(1, contar("SELECT count(*) FROM telemetria.balance_transformador WHERE id_corrida = '" + corrida + "'"));

        // 3) el grupo de conexiones sigue sirviendo despues del error
        assertEquals(1, repo.consultarBalance(corrida, 0).length);
    }

    @Test
    void variosHilosEscribenConUnGrupoPequeno() throws Exception {
        RepositorioJdbc pequeno = new RepositorioJdbc(bd, 2);            // 6 hilos, solo 2 conexiones
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> tareas = new ArrayList<>();
            for (int h = 0; h < 6; h++) {
                final int hilo = h;
                tareas.add(pool.submit(() -> {
                    Lectura[] lote = new Lectura[20];
                    for (int i = 0; i < lote.length; i++) {
                        lote[i] = lectura("TST-SM" + hilo, i * 30000L, "NORMAL");
                    }
                    pequeno.guardarLecturas(CORRIDA, lote);
                    return null;
                }));
            }
            for (Future<?> f : tareas) {
                f.get(60, TimeUnit.SECONDS);                              // si alguna fallo, se propaga aqui
            }
        } finally {
            pool.shutdownNow();
            pequeno.cerrar();
        }
        assertEquals(120, contar("SELECT count(*) FROM telemetria.lectura WHERE id_corrida = '" + CORRIDA + "'"));
    }

    @Test
    void elGrupoReabreUnaConexionQueCayo() throws Exception {
        String url = BdPrueba.urlPrueba();
        String app = "ami-prueba-pool";
        ConexionBD propia = new ConexionBD(url + (url.contains("?") ? "&" : "?") + "ApplicationName=" + app,
                BdPrueba.usuarioPrueba());
        RepositorioJdbc unica = new RepositorioJdbc(propia, 1);
        try {
            ReporteCampo r = new ReporteCampo("TST-REP-POOL", 1735689630000L, "CUAD", "TST-T1", "TST-SM1", "x", "Alta", "A", 1L);
            unica.guardarReporte(r);                                     // abre la unica conexion
            // se mata esa conexion desde fuera (solo las de esta prueba, por application_name)
            BdPrueba.ejecutar(bd, "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = '"
                    + app + "'");
            Thread.sleep(500);
            r.estadoAtencion = "B";
            unica.guardarReporte(r);                                     // isValid detecta la rota y reabre
            assertEquals(1, contar("SELECT count(*) FROM telemetria.reporte_campo WHERE id_reporte = 'TST-REP-POOL' "
                    + "AND estado_atencion = 'B'"));
        } finally {
            unica.cerrar();
        }
    }

    @Test
    void referenciaIdaYVuelta() throws Exception {
        repo.cargarReferencia(List.of(
                new BalanceTransformador("TST-T1", "TST-MT", 1, 1000.0, 960.0, 40.0, 4.0, "NORMAL", 0, 0, 0)));
        boolean encontrada = false;
        for (BalanceTransformador b : repo.leerReferencia()) {
            if (b.transformerId.equals("TST-T1") && b.mes == 1) {
                encontrada = true;
                assertEquals(960.0, b.energiaMedidoresKwh, 1e-9);
            }
        }
        assertTrue(encontrada);
    }

    @Test
    void buscarUsuario() throws Exception {
        String u = "tst-usuario";
        BdPrueba.ejecutar(bd, "INSERT INTO seguridad.usuario (usuario, clave_hash, rol) VALUES ('" + u + "', 'abc', 'ANALISTA')");
        BdPrueba.ejecutar(bd, "INSERT INTO seguridad.asignacion_zona (usuario_id, zona) "
                + "SELECT usuario_id, 'Zona de prueba' FROM seguridad.usuario WHERE usuario = '" + u + "'");
        UsuarioRegistrado reg = repo.buscarUsuario(u);
        assertEquals(Rol.Analista, reg.rol);
        assertEquals("abc", reg.claveHash);
        assertEquals(1, reg.zonas.length);
        assertThrows(AccesoDenegado.class, () -> repo.buscarUsuario("tst-no-existe"));
    }

    // R14: cuenta eventos por transformador y mes sin sumar el mismo medidor en el mismo instante
    @Test
    void contarEventosPorTransformadorYMesSinDuplicados() throws Exception {
        long enero = 1735689630000L;               // 2025-01-01 00:00:30 UTC
        long febrero = 1738368030000L;             // 2025-02-01 00:00:30 UTC
        repo.guardarEventos(CORRIDA, new EventoRed[] {
            new EventoRed("TST-SM1", "TST-T1", enero, "LAST_GASP", "CORTE", 1, "", 5L),
            new EventoRed("TST-SM1", "TST-T1", enero, "LAST_GASP", "CORTE", 1, "", 6L),      // duplicado exacto
            new EventoRed("TST-SM2", "TST-T1", enero, "LAST_GASP", "CORTE", 1, "", 7L),
            new EventoRed("TST-SM1", "TST-T1", febrero, "LAST_GASP", "CORTE", 1, "", 8L),
            new EventoRed("TST-SM1", "TST-T1", enero, "VOLTAGE_SAG", "CAIDA_TENSION", 3, "", 9L)});
        java.util.Map<String, Integer> cortes = repo.contarEventos("LAST_GASP", 1, 12);
        assertEquals(2, cortes.get("TST-T1|1"));
        assertEquals(1, cortes.get("TST-T1|2"));
        java.util.Map<String, Integer> soloEnero = repo.contarEventos("LAST_GASP", 1, 1);
        assertEquals(2, soloEnero.get("TST-T1|1"));
        assertTrue(!soloEnero.containsKey("TST-T1|2"));
        assertEquals(1, repo.contarEventos("VOLTAGE_SAG", 1, 12).get("TST-T1|1"));
    }

    // R14: la ultima corrida es la que termino despues (fin mas reciente); fechas lejanas para no chocar con corridas reales
    @Test
    void ultimaCorridaEsLaDeFinMasReciente() throws Exception {
        long anio2100 = 4102444800000L;            // 2100-01-01 00:00:00 UTC
        repo.guardarResultado(resultado("TST-ult-2",
                new BalanceTransformador[] {balance(1, 1000.0, 960.0, "NORMAL")}, new BalanceCircuito[0]),
                anio2100 + 86_400_000L);
        repo.guardarResultado(resultado("TST-ult-1",
                new BalanceTransformador[] {balance(1, 1000.0, 960.0, "NORMAL")}, new BalanceCircuito[0]),
                anio2100);
        assertEquals("TST-ult-2", repo.ultimaCorrida());
    }
}
