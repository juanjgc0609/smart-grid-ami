package ami.dist.acceso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.AccesoDenegado;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import com.zeroc.Ice.Util;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** R14: el Proxy de proteccion de la consulta externa (ProxyAccesoConsultaExterna). */
@Timeout(20)
class AccesoConsultaExternaTest {

    // Zona propia: se delega, y al RealSubject le llegan las zonas de la SESION aunque el cliente mande otras.
    @Test
    void consultaPermitidaIgnoraLasZonasDelCliente() throws Exception {
        try (var e = new AccesoTest.Entorno()) {
            var sesion = e.gestor.iniciarSesion("regulador01", "regulador01");
            var credencial = new Credencial(sesion.token, new String[] {"Z2", "Z3"});    // el cliente intenta colar zonas

            var indices = e.consulta.consultarIndices(credencial, "Z1", 1, 12);
            var historial = e.consulta.consultarHistorialConsumo(credencial, "Z1", 1, 12);

            assertEquals(1, indices.length);
            assertEquals("Z1", indices[0].zona);
            assertEquals(1, historial.length);
            assertArrayEquals(new String[] {"Z1"}, e.zonasConsulta.get());
            assertEquals(2, e.llamadasConsulta.get());
            assertEquals(2, e.accesos.llamadasDelegadas());
            assertEquals(0, e.accesos.accesosDenegados());
        }
    }

    // Zona ajena: AccesoDenegado, el RealSubject NO se llama y el contador de denegados sube en 1 por intento.
    // Aunque el cliente declare en su credencial la zona ajena, se usa la de la sesion.
    @Test
    void zonaAjenaSeDeniegaSinLlamarAlRealSubject() throws Exception {
        try (var e = new AccesoTest.Entorno()) {
            var sesion = e.gestor.iniciarSesion("regulador01", "regulador01");
            var credencial = new Credencial(sesion.token, new String[] {"Z2"});

            var denegado = assertThrows(AccesoDenegado.class,
                    () -> e.consulta.consultarIndices(credencial, "Z2", 1, 12));
            assertTrue(denegado.razon.contains("zona no permitida"));
            assertEquals(1, e.accesos.accesosDenegados());

            assertThrows(AccesoDenegado.class, () -> e.consulta.consultarHistorialConsumo(credencial, "Z2", 1, 12));
            assertEquals(2, e.accesos.accesosDenegados());

            assertEquals(0, e.llamadasConsulta.get());
            assertEquals(0, e.accesos.llamadasDelegadas());
        }
    }

    // Sin sesion o con un token inventado: AccesoDenegado y no llega nada al RealSubject.
    @Test
    void tokenFalsoSeDeniega() {
        try (var e = new AccesoTest.Entorno()) {
            var falsa = new Credencial("token-inventado", new String[] {"Z1"});

            var denegado = assertThrows(AccesoDenegado.class, () -> e.consulta.consultarIndices(falsa, "Z1", 1, 12));
            assertEquals("sesion invalida o cerrada", denegado.razon);
            assertEquals(1, e.accesos.accesosDenegados());
            assertEquals(0, e.llamadasConsulta.get());
        }
    }

    // Si el RealSubject cae (su servant ya no existe), el tercero recibe ErrorAmi, no una excepcion de ICE.
    @Test
    void realSubjectCaidoDaErrorAmi() throws Exception {
        try (var e = new AccesoTest.Entorno()) {
            var sesion = e.gestor.iniciarSesion("regulador01", "regulador01");
            var credencial = new Credencial(sesion.token, new String[0]);
            assertEquals(1, e.consulta.consultarIndices(credencial, "Z1", 1, 12).length);    // antes de caer, funciona

            e.adaptador.remove(Util.stringToIdentity("InternoConsulta"));                     // el RealSubject desaparece

            var error = assertThrows(ErrorAmi.class, () -> e.consulta.consultarIndices(credencial, "Z1", 1, 12));
            assertEquals("consulta externa no disponible", error.razon);
        }
    }
}
