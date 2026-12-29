package ami.dist.acceso;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import org.junit.jupiter.api.*;

@Timeout(20)
class AccesoCasosTest {

    // Un inicio de sesion correcto devuelve rol, usuario y zonas, y cada sesion recibe su propio
    // token: cerrar una no afecta a la otra del mismo usuario.
    @Test
    void inicioCorrectoEntregaRolZonasYTokensIndependientes() throws Exception {
        try (var entorno = new AccesoTest.Entorno()) {
            var sesionUno = entorno.gestor.iniciarSesion("operador01", "operador01");
            var sesionDos = entorno.gestor.iniciarSesion("operador01", "operador01");

            assertEquals(Rol.Operador, sesionUno.rol);
            assertEquals("operador01", sesionUno.usuario);
            assertArrayEquals(new String[]{"Z1"}, sesionUno.zonas);
            assertFalse(sesionUno.token.isEmpty());
            assertNotEquals(sesionUno.token, sesionDos.token);

            entorno.gestor.cerrarSesion(sesionUno.token);

            var credencialDos = new Credencial(sesionDos.token, new String[0]);
            assertNotNull(entorno.estado.consultarEstado(credencialDos));
        }
    }

    // Una clave incorrecta y un usuario inexistente dan el mismo mensaje: quien ataca no puede
    // averiguar que cuentas existen. Ninguno de los dos intentos llega a los servicios internos.
    @Test
    void claveIncorrectaYUsuarioDesconocidoNoRevelanLaCuenta() {
        try (var entorno = new AccesoTest.Entorno()) {
            var claveIncorrecta = assertThrows(AccesoDenegado.class,
                () -> entorno.gestor.iniciarSesion("operador01", "incorrecta"));
            var usuarioDesconocido = assertThrows(AccesoDenegado.class,
                () -> entorno.gestor.iniciarSesion("nadie", "incorrecta"));

            assertEquals("credenciales invalidas", claveIncorrecta.razon);
            assertEquals(claveIncorrecta.razon, usuarioDesconocido.razon);
            assertEquals(2, entorno.accesos.accesosDenegados());
            assertEquals(0, entorno.accesos.llamadasDelegadas());
        }
    }

    // Con un token que no corresponde a ninguna sesion, el servicio de acceso rechaza la peticion
    // y no la delega: estado y analitica nunca ven trafico sin autenticar.
    @Test
    void sesionInexistenteNoDelegaNingunaConsulta() {
        try (var entorno = new AccesoTest.Entorno()) {
            var credencial = new Credencial("inexistente", new String[]{"Z1"});

            assertThrows(AccesoDenegado.class, () -> entorno.estado.consultarEstado(credencial));
            assertThrows(AccesoDenegado.class, () -> entorno.analitica.consultarBalance(credencial, "c", 1));

            assertNull(entorno.zonasRecibidas.get());
            assertEquals(0, entorno.llamadasAnalitica.get());
            assertEquals(0, entorno.accesos.llamadasDelegadas());
        }
    }

    // El administrador tiene permiso sobre el estado y sobre la analitica: la politica por rol
    // deja pasar sus tres llamadas, y cada una se delega al servicio interno.
    @Test
    void administradorPuedeConsultarEstadoYEjecutarAnalitica() throws Exception {
        try (var entorno = new AccesoTest.Entorno()) {
            var sesion = entorno.gestor.iniciarSesion("admin01", "admin01");
            var credencial = new Credencial(sesion.token, new String[0]);

            assertEquals(Rol.Administrador, sesion.rol);
            assertEquals("Z1", entorno.estado.consultarEstado(credencial)[0].zona);
            assertNotNull(entorno.analitica.ejecutarBalanceAnual(credencial,
                new ParametrosAnalitica(1, 12, new String[0], 1)));
            assertEquals(0, entorno.analitica.consultarBalance(credencial, "c", 1).length);
            assertEquals(3, entorno.accesos.llamadasDelegadas());
        }
    }

    // Cada llamada autenticada renueva la sesion; con el reloj simulado, 99 + 99 unidades de
    // actividad la mantienen viva y 100 sin usarla la expiran. Evita sesiones abandonadas abiertas.
    @Test
    void actividadRenuevaSesionYExpiraEnElLimiteDeInactividad() throws Exception {
        try (var entorno = new AccesoTest.Entorno()) {
            var sesion = entorno.gestor.iniciarSesion("analista01", "analista01");
            var credencial = new Credencial(sesion.token, new String[0]);

            entorno.reloj.addAndGet(99);
            entorno.estado.consultarEstado(credencial);
            entorno.reloj.addAndGet(99);
            entorno.analitica.consultarBalance(credencial, "c", 1);

            entorno.reloj.addAndGet(100);
            assertThrows(AccesoDenegado.class, () -> entorno.analitica.consultarBalance(credencial, "c", 1));
            assertEquals(1, entorno.llamadasAnalitica.get());
        }
    }

    // El operador no tiene permiso sobre balances (la analitica no se llama), cerrar sesion es
    // idempotente (repetir o cerrar un token ausente no falla) y un token cerrado ya no sirve.
    @Test
    void operadorNoPuedeConsultarBalancesYCerrarSesionEsIdempotente() throws Exception {
        try (var entorno = new AccesoTest.Entorno()) {
            var sesion = entorno.gestor.iniciarSesion("operador01", "operador01");
            var credencial = new Credencial(sesion.token, new String[0]);

            assertThrows(AccesoDenegado.class, () -> entorno.analitica.consultarBalance(credencial, "c", 1));

            entorno.gestor.cerrarSesion(sesion.token);
            entorno.gestor.cerrarSesion(sesion.token);
            entorno.gestor.cerrarSesion("ausente");

            assertThrows(AccesoDenegado.class, () -> entorno.estado.consultarEstado(credencial));
            assertEquals(0, entorno.llamadasAnalitica.get());
        }
    }
}
