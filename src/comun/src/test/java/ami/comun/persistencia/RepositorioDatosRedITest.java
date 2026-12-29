package ami.comun.persistencia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.SenalCritica;
import org.junit.jupiter.api.Test;

/** El servant delega en un RepositorioDatos; se prueba directamente (sin ICE) sobre RepositorioMemoria. */
class RepositorioDatosRedITest {

    private static Lectura lectura(String meter) {
        return new Lectura(meter, "T-1", 1L, 120.0, 1.0, 10.0, "NORMAL", 2L);
    }

    private static BalanceTransformador balance(int mes) {
        BalanceTransformador b = new BalanceTransformador();
        b.transformerId = "T-1";
        b.circuitId = "C-1";
        b.mes = mes;
        b.clasificacion = "NORMAL";
        return b;
    }

    @Test
    void guardarEstadosYObtenerEstadosDevuelvenLoGuardado() throws Exception {
        RepositorioMemoria memoria = new RepositorioMemoria();
        RepositorioDatosRedI servant = new RepositorioDatosRedI(memoria);
        assertEquals(0, servant.obtenerEstados(null).length);
        servant.guardarEstados(new EstadoTransformador[] {
            new EstadoTransformador("T-1", "C-1", "Z", EstadoOperativo.Alerta, "OVERLOAD", 1L, 2L)}, null);
        servant.guardarEstados(new EstadoTransformador[] {
            new EstadoTransformador("T-1", "C-1", "Z", EstadoOperativo.Critico, "TAMPER", 3L, 4L)}, null);
        EstadoTransformador[] r = servant.obtenerEstados(null);
        assertEquals(1, r.length);
        assertEquals(EstadoOperativo.Critico, r[0].estado);
        assertEquals(3L, r[0].tsMedicion);
        assertEquals(1, memoria.obtenerEstados().length);
    }

    @Test
    void guardaLecturasYCuentaLoGuardado() throws Exception {
        RepositorioMemoria memoria = new RepositorioMemoria();
        RepositorioDatosRedI servant = new RepositorioDatosRedI(memoria);
        servant.guardarLecturas("c1", new Lectura[] {lectura("M1"), lectura("M2")}, null);
        assertEquals(2, memoria.lecturasGuardadas());
        assertEquals(2, servant.lecturasGuardadas());
        assertEquals(1, servant.llamadas());
        assertEquals(0, servant.errores());
    }

    @Test
    void bandejaYEventosCriticosSonIdempotentes() throws Exception {
        RepositorioMemoria memoria = new RepositorioMemoria();
        RepositorioDatosRedI servant = new RepositorioDatosRedI(memoria);
        SenalCritica s = new SenalCritica("c1-M1-1", "M1", 1L, lectura("M1"));
        assertEquals(1, servant.registrarEnBandeja("c1", new SenalCritica[] {s}, null).length);
        EventoRed ev = new EventoRed("M1", "T-1", 1L, "NORMAL", "X", 1, "c1-M1-1", 2L);
        assertEquals(1, servant.guardarEventosCriticos("c1", new EventoRed[] {ev}, new String[] {"c1-M1-1"}, null));
        assertEquals(0, servant.guardarEventosCriticos("c1", new EventoRed[] {ev}, new String[] {"c1-M1-1"}, null));
        assertEquals(1, servant.criticosInsertados());
        assertEquals(0, servant.pendientesBandeja(10, null).length);
    }

    @Test
    void guardarResultadoConInicioYConsultarBalancePorMes() throws Exception {
        RepositorioDatosRedI servant = new RepositorioDatosRedI(new RepositorioMemoria());
        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = "corrida-1";
        r.porTransformador = new BalanceTransformador[] {balance(1), balance(2)};
        servant.guardarResultado(r, 1735689600000L, null);
        assertEquals(2, servant.consultarBalance("corrida-1", 0, null).length);     // mes <= 0 = todos
        assertEquals(1, servant.consultarBalance("corrida-1", 2, null).length);
        assertEquals(0, servant.consultarBalance("otra", 0, null).length);
    }

    @Test
    void usuarioDesconocidoEsAccesoDenegadoYNoCuentaComoError() {
        RepositorioDatosRedI servant = new RepositorioDatosRedI(new RepositorioMemoria());
        assertThrows(AccesoDenegado.class, () -> servant.buscarUsuario("nadie", null));
        assertEquals(0, servant.errores());
    }

    @Test
    void unaExcepcionInesperadaSeConvierteEnErrorAmiYSeCuenta() {
        RepositorioMemoria roto = new RepositorioMemoria() {
            @Override
            public void guardarLecturas(String idCorrida, Lectura[] lote) {
                throw new IllegalStateException("base caida");
            }
        };
        RepositorioDatosRedI servant = new RepositorioDatosRedI(roto);
        ErrorAmi e = assertThrows(ErrorAmi.class, () -> servant.guardarLecturas("c1", new Lectura[] {lectura("M1")}, null));
        assertEquals("error interno del repositorio", e.razon);
        assertEquals(1, servant.errores());
        assertEquals(0, servant.lecturasGuardadas());
    }

    @Test
    void laValidacionPropiaLlegaAlClienteYElErrorJdbcSeOculta() {
        RepositorioDatosRedI servant = new RepositorioDatosRedI(new RepositorioMemoria());
        EventoRed sinId = new EventoRed("M1", "T-1", 1L, "NORMAL", "X", 1, "", 2L);
        ErrorAmi v = assertThrows(ErrorAmi.class,
                () -> servant.guardarEventosCriticos("c1", new EventoRed[] {sinId}, new String[] {"x"}, null));
        assertTrue(v.razon.contains("sin idMensaje"));

        RepositorioMemoria jdbc = new RepositorioMemoria() {
            @Override
            public int guardarEventosCriticos(String c, EventoRed[] e, String[] ids) throws ErrorAmi {
                throw new ErrorAmi("Error de base de datos en x: detalle SQL", new java.sql.SQLException("sql"));
            }
        };
        ErrorAmi g = assertThrows(ErrorAmi.class,
                () -> new RepositorioDatosRedI(jdbc).guardarEventosCriticos("c1", new EventoRed[0], new String[0], null));
        assertEquals("error del repositorio", g.razon);
    }

    @Test
    void unArgumentoInvalidoEnviaSuMensaje() {
        RepositorioMemoria memoria = new RepositorioMemoria() {
            @Override
            public void guardarLecturas(String idCorrida, Lectura[] lote) {
                throw new IllegalArgumentException("lote vacio");
            }
        };
        ErrorAmi e = assertThrows(ErrorAmi.class,
                () -> new RepositorioDatosRedI(memoria).guardarLecturas("c1", new Lectura[0], null));
        assertEquals("lote vacio", e.razon);
    }
}
