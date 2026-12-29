package ami.simulador.inyeccion;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.Lectura;
import ami.comun.eventos.CodigosEvento;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Terminal portatil y alertas: que codigos se pueden inyectar y que los metadatos no se acumulan. */
class InyectableTest {
    @Test void inyectableAceptaCriticosYAlertasPeroNoNormalNiDesconocidos() {
        var tabla = new CodigosEvento();
        for (String c : new String[]{"LAST_GASP", "TAMPER_ALARM", "FRAUD", "VOLTAGE_SAG", "OVERLOAD", "overload"})
            assertTrue(InyectorEventos.inyectable(tabla, c), c);
        for (String c : new String[]{"NORMAL", "FOO", "", null})
            assertFalse(InyectorEventos.inyectable(tabla, c), String.valueOf(c));
    }

    @Test void olvidarQuitaLosMetadatosDeUnaInyectada() {
        var inyector = new InyectorEventos(0, List.of("LAST_GASP"), 1,
                List.of(new InyectorEventos.Programado(0, "SM-1", "OVERLOAD")), new RegistroInyecciones());
        Lectura normal = new Lectura("SM-1", "T-1", 1, 120, 1, 1, "NORMAL", 0);
        Lectura inyectada = inyector.aplicar(normal, 0);
        assertEquals("OVERLOAD", inyectada.codigoEvento);
        assertEquals(2, inyector.metadatosPendientes());      // origen y codigo original
        inyector.olvidar(inyectada);
        assertEquals(0, inyector.metadatosPendientes());
        assertEquals("REAL", inyector.origen(inyectada));
    }

    @Test void cantidadCriticasNoCuentaLasAlertas() {
        var registro = new RegistroInyecciones();
        var inyector = new InyectorEventos(0, List.of("LAST_GASP"), 1, List.of(
                new InyectorEventos.Programado(0, "SM-1", "LAST_GASP"),
                new InyectorEventos.Programado(0, "SM-2", "OVERLOAD")), registro);
        inyector.aplicar(new Lectura("SM-1", "T-1", 1, 120, 1, 1, "NORMAL", 0), 0);
        inyector.aplicar(new Lectura("SM-2", "T-1", 1, 120, 1, 1, "NORMAL", 0), 0);
        assertEquals(2, registro.cantidad());
        assertEquals(1, registro.cantidadCriticas(new CodigosEvento()));
    }
}
