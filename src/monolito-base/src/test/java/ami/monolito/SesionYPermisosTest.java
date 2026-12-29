package ami.monolito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.AccesoDenegado;
import SmartGrid.Credencial;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.Rol;
import SmartGrid.Sesion;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Inicio de sesion y autorizacion por rol, a traves de ICE. */
class SesionYPermisosTest {

    @Test
    void inicioDeSesionCorrectoDevuelveTokenRolYZonas(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Sesion s = m.sesiones().iniciarSesion("operador01", "operador01");
            assertEquals("operador01", s.usuario);
            assertEquals(Rol.Operador, s.rol);
            assertFalse(s.token.isEmpty());
            assertEquals(1, s.zonas.length);
        }
    }

    @Test
    void claveIncorrectaOUsuarioDesconocidoSeRechazan(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            assertThrows(AccesoDenegado.class, () -> m.sesiones().iniciarSesion("operador01", "incorrecta"));
            assertThrows(AccesoDenegado.class, () -> m.sesiones().iniciarSesion("nadie", "nadie"));
        }
    }

    @Test
    void operadorNoPuedeEjecutarLaAnalitica(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial operador = m.credencial("operador01");
            ParametrosAnalitica p = new ParametrosAnalitica(1, 12, new String[0], 1);
            assertThrows(AccesoDenegado.class, () -> m.analitica().ejecutarBalanceAnual(operador, p));
            assertThrows(AccesoDenegado.class, () -> m.analitica().consultarBalance(operador, "x", 1));
        }
    }

    @Test
    void sinSesionOConSesionCerradaNoSePuedeConsultar(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial falsa = new Credencial("token-inventado", new String[0]);
            assertThrows(AccesoDenegado.class, () -> m.estadoRed().consultarEstado(falsa));

            Credencial cred = m.credencial("operador01");
            m.estadoRed().consultarEstado(cred);                   // con sesion vigente funciona
            m.sesiones().cerrarSesion(cred.token);
            assertThrows(AccesoDenegado.class, () -> m.estadoRed().consultarEstado(cred));
        }
    }

    @Test
    void lasZonasSalenDeLaSesionNoDeLaCredencial(@TempDir Path tmp) throws Exception {
        try (MonolitoDePrueba m = new MonolitoDePrueba(tmp)) {
            Credencial c = m.credencial("operador01");
            // el cliente intenta colarse con todas las zonas: se ignora
            Credencial tramposa = new Credencial(c.token, m.mapa.zonas().toArray(new String[0]));
            int propias = m.estadoRed().consultarEstado(c).length;
            assertEquals(propias, m.estadoRed().consultarEstado(tramposa).length);
            assertEquals(2, propias);       // 2 transformadores por circuito en la muestra
        }
    }
}
