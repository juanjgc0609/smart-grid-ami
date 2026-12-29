package ami.comun.seguridad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.Rol;
import SmartGrid.Sesion;
import ami.comun.persistencia.RepositorioMemoria;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Expiracion de sesiones por inactividad, con un reloj manual (sin sleep). */
class GestorSesionesTest {

    private static final long DURACION = 1000;
    private final AtomicLong reloj = new AtomicLong(10_000);
    private GestorSesiones gestor;

    @BeforeEach
    void preparar() {
        RepositorioMemoria repo = new RepositorioMemoria();
        repo.agregarUsuario("ana", "clave", Rol.Operador, "Zona1");
        gestor = new GestorSesiones(repo, DURACION, reloj::get);
    }

    @Test
    void sesionVigenteSeValida() throws Exception {
        Sesion s = gestor.iniciar("ana", "clave");
        reloj.addAndGet(DURACION - 1);
        assertNotNull(gestor.validar(s.token));
    }

    @Test
    void sesionInactivaVenceYSeBorra() throws Exception {
        Sesion s = gestor.iniciar("ana", "clave");
        reloj.addAndGet(DURACION);
        assertNull(gestor.validar(s.token));
        assertEquals(0, gestor.sesionesActivas());
    }

    @Test
    void cadaUsoRenuevaLaInactividad() throws Exception {
        Sesion s = gestor.iniciar("ana", "clave");
        for (int i = 0; i < 5; i++) {
            reloj.addAndGet(DURACION - 1);               // nunca pasa DURACION entre dos usos
            assertNotNull(gestor.validar(s.token));
        }
        reloj.addAndGet(DURACION);
        assertNull(gestor.validar(s.token));
    }

    @Test
    void alIniciarSesionSePurganLasVencidas() throws Exception {
        gestor.iniciar("ana", "clave");
        gestor.iniciar("ana", "clave");
        assertEquals(2, gestor.sesionesActivas());
        reloj.addAndGet(DURACION);
        Sesion nueva = gestor.iniciar("ana", "clave");
        assertEquals(1, gestor.sesionesActivas());       // las dos vencidas se purgaron, queda la nueva
        assertNotNull(gestor.validar(nueva.token));
    }

    @Test
    void duracionNoPositivaSeRechaza() {
        assertThrows(IllegalArgumentException.class, () -> new GestorSesiones(new RepositorioMemoria(), 0, reloj::get));
    }
}
