package ami.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.ServicioNoDisponible;
import SmartGrid.Sesion;
import ami.cliente.red.ServiciosOperador;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GestorSesionesTest {

    // Doble de la capa ICE: usuarios "op" (Operador) y "an" (Analista), clave = usuario.
    static final class ServiciosFalsos implements ServiciosOperador {
        final AtomicInteger cierres = new AtomicInteger();
        CompletableFuture<ResultadoAnalitica> balance = new CompletableFuture<>();
        ParametrosAnalitica ultimos;
        boolean estadoCaido = false;

        @Override
        public Sesion iniciarSesion(String usuario, String clave) throws ErrorAmi {
            if (!usuario.equals(clave)) {
                throw new AccesoDenegado("credenciales invalidas");
            }
            Rol rol = usuario.equals("an") ? Rol.Analista : Rol.Operador;
            return new Sesion("t-" + usuario, usuario, rol, new String[] {"Z1"});
        }

        @Override
        public EstadoTransformador[] suscribir() throws ErrorAmi {
            if (estadoCaido) {
                throw new ServicioNoDisponible("estado-red caido");
            }
            return new EstadoTransformador[] {
                new EstadoTransformador("T-1", "C-1", "Z1", EstadoOperativo.Normal, "NORMAL", 10, 0),
                new EstadoTransformador("T-2", "C-1", "Z1", EstadoOperativo.Alerta, "VOLTAGE_SAG", 10, 0)};
        }

        @Override
        public EstadoTransformador[] consultarEstado() throws ErrorAmi {
            return suscribir();
        }

        @Override
        public CompletableFuture<ResultadoAnalitica> ejecutarBalanceAnual(ParametrosAnalitica p) {
            ultimos = p;
            return balance;
        }

        @Override
        public BalanceTransformador[] consultarBalance(String idCorrida, int mes) {
            return new BalanceTransformador[0];
        }

        @Override
        public void cerrar() {
            cierres.incrementAndGet();
        }
    }

    private final ServiciosFalsos falsos = new ServiciosFalsos();
    private final GestorSesiones gestor = new GestorSesiones(m -> falsos, "registro", 0, 30);

    @AfterEach
    void apagar() {
        gestor.apagar();
    }

    @Test
    void loginDevuelveTokenOpacoYFotoInicial() throws Exception {
        SesionOperador s = gestor.iniciar("op", "op");
        Dto.SesionWeb dto = s.comoDto();
        assertEquals("op", dto.usuario());
        assertEquals("Operador", dto.rol());
        assertNotEquals("t-op", dto.token(), "el token del servicio no sale del servidor");
        Dto.Resumen r = s.resumen();
        assertTrue(r.hayFoto());
        assertEquals(2, r.transformadores());
        assertEquals(1, r.contadores().get("Alerta"));
        assertEquals(1, r.circuitos().size());
        assertEquals(s, gestor.exigir(dto.token()));
    }

    @Test
    void credencialesMalasNoCreanSesion() {
        assertThrows(AccesoDenegado.class, () -> gestor.iniciar("op", "otra"));
        assertEquals(0, gestor.activas());
    }

    @Test
    void siFallaLaSuscripcionSeCierraLaSesionDelServicio() {
        falsos.estadoCaido = true;
        assertThrows(ServicioNoDisponible.class, () -> gestor.iniciar("op", "op"));
        assertEquals(1, falsos.cierres.get());
        assertEquals(0, gestor.activas());
    }

    @Test
    void tokenDesconocidoOCerradoEsDenegado() throws Exception {
        assertThrows(AccesoDenegado.class, () -> gestor.exigir("nada"));
        assertThrows(AccesoDenegado.class, () -> gestor.exigir(null));
        SesionOperador s = gestor.iniciar("op", "op");
        gestor.cerrar(s.token());
        assertThrows(AccesoDenegado.class, () -> gestor.exigir(s.token()));
        assertEquals(1, falsos.cierres.get());
    }

    @Test
    void operadorNoPuedeLanzarBalance() throws Exception {
        SesionOperador s = gestor.iniciar("op", "op");
        assertThrows(AccesoDenegado.class, () -> s.lanzarBalance(new Dto.Parametros(1, 12, 0, null)));
    }

    @Test
    void mesesInvalidosSeRechazan() throws Exception {
        SesionOperador s = gestor.iniciar("an", "an");
        assertThrows(IllegalArgumentException.class, () -> s.lanzarBalance(new Dto.Parametros(5, 2, 0, null)));
        assertThrows(IllegalArgumentException.class, () -> s.lanzarBalance(new Dto.Parametros(0, 2, 0, null)));
        assertThrows(IllegalArgumentException.class, () -> s.lanzarBalance(new Dto.Parametros(1, 13, 0, null)));
    }

    @Test
    void balanceAsincronoPasaDeEnCursoATerminado() throws Exception {
        SesionOperador s = gestor.iniciar("an", "an");
        Dto.Trabajo t = s.lanzarBalance(new Dto.Parametros(1, 2, 4, null));
        assertEquals("EN_CURSO", t.estado());
        assertEquals(4, falsos.ultimos.trabajadores);
        assertEquals(0, falsos.ultimos.transformadores.length);

        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = "c1";
        r.implementacion = "distribuida";
        r.porCircuito = new BalanceCircuito[] {
            new BalanceCircuito("C-1", 1, 100, 90, 10, 10, 1),
            new BalanceCircuito("C-2", 1, 100, 100, 0, 0, 0)};
        r.porTransformador = new BalanceTransformador[0];
        r.transformadoresCriticos = new String[0];
        r.circuitosCriticos = new String[0];
        falsos.balance.complete(r);

        Dto.Trabajo fin = s.trabajo(t.id());
        assertEquals("TERMINADO", fin.estado());
        List<Dto.Mes> meses = fin.resultado().meses();
        assertEquals(1, meses.size());
        assertEquals(200, meses.get(0).inyectadaKwh(), 1e-9);
        assertEquals(5.0, meses.get(0).porcentajePerdidas(), 1e-9);
        assertFalse(s.trabajos().isEmpty());
        assertEquals(null, s.trabajos().get(0).resultado(), "la lista no lleva el detalle");
    }

    @Test
    void balanceFallidoGuardaLaRazon() throws Exception {
        SesionOperador s = gestor.iniciar("an", "an");
        Dto.Trabajo t = s.lanzarBalance(new Dto.Parametros(1, 12, 0, List.of()));
        falsos.balance.completeExceptionally(new ServicioNoDisponible("analitica caida"));
        Dto.Trabajo fin = s.trabajo(t.id());
        assertEquals("FALLIDO", fin.estado());
        assertEquals("analitica caida", fin.error());
    }

    @Test
    void cambiosPorCallbackSeVenEnElResumen() throws Exception {
        SesionOperador s = gestor.iniciar("op", "op");
        s.modelo().aplicarCambios(new EstadoTransformador[] {
            new EstadoTransformador("T-1", "C-1", "Z1", EstadoOperativo.Critico, "LAST_GASP", 20, 0)});
        Dto.Resumen r = s.resumen();
        assertEquals(1, r.contadores().get("Critico"));
        assertEquals(1, r.cambiosAplicados());
        assertEquals(1, s.modelo().ultimasAlertas().size());
    }
}
