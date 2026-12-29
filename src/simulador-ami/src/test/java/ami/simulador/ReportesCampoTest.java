package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.GestorReportesCampo;
import SmartGrid.Ingesta;
import SmartGrid.IngestaPrx;
import SmartGrid.Lectura;
import SmartGrid.ReporteCampo;
import ami.comun.eventos.CodigosEvento;
import ami.simulador.campo.*;
import ami.simulador.canal.*;
import com.zeroc.Ice.Util;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** R1.3: la terminal de campo envia los reportes de la cuadrilla a C7 GestorReportesCampo. */
class ReportesCampoTest {

    /** Canal que solo guarda los reportes; "acepta" decide la respuesta del servidor. */
    private static final class CanalReportes implements CanalEnvio {
        final List<ReporteCampo> recibidos = new ArrayList<>();
        boolean acepta = true;
        @Override public ResultadoEnvio enviar(Lectura[] lote) { throw new AssertionError("no debe enviar lecturas"); }
        @Override public boolean registrarReporte(ReporteCampo r) { recibidos.add(r); return acepta; }
        @Override public void cerrar() { }
    }

    private ControlCampo control(ReportesCampo reportes) {
        return new ControlCampo(Map.of(), Map.of("T-101", "MACRO-T-101"), Set.of(), new CodigosEvento(),
                new AtomicBoolean()::get, () -> "corrida=prueba", () -> { }, reportes);
    }

    @Test void reportarArmaElReporteDelMenuYLoEnvia() {
        var canal = new CanalReportes();
        var control = control(new ReportesCampo("c1", canal, t -> 1_735_689_630_000L, () -> 1_000L));
        String respuesta = control.ejecutar(ComandoCampo.analizar("reportar CUAD-03 T-101 1"));
        assertTrue(respuesta.contains("registrado"), respuesta);
        assertEquals(1, canal.recibidos.size());
        ReporteCampo r = canal.recibidos.get(0);
        assertEquals("REP-c1-1", r.idReporte);
        assertEquals("CUAD-03", r.tecnicoId);
        assertEquals("T-101", r.transformerId);
        assertEquals("MACRO-T-101", r.meterId);
        assertEquals("fusible primario fundido", r.tipoEvento);
        assertEquals("Alta", r.prioridad);
        assertEquals(ReportesCampo.ESTADO_INICIAL, r.estadoAtencion);
        assertEquals(1_735_689_630_000L, r.fechaHora);   // reloj simulado del transformador
        assertEquals(1_000L, r.tsEmision);              // reloj real

        control.ejecutar(ComandoCampo.analizar("reportar CUAD-03 T-101 2"));
        assertEquals("REP-c1-2", canal.recibidos.get(1).idReporte);   // consecutivo por corrida
        assertEquals("Media", canal.recibidos.get(1).prioridad);
    }

    @Test void rechazaEventoOTransformadorInvalidoSinEnviar() {
        var canal = new CanalReportes();
        var control = control(new ReportesCampo("c1", canal, t -> 0L));
        assertThrows(IllegalArgumentException.class, () -> control.ejecutar(ComandoCampo.analizar("reportar CUAD-03 T-101 9")));
        assertThrows(IllegalArgumentException.class, () -> control.ejecutar(ComandoCampo.analizar("reportar CUAD-03 T-999 1")));
        assertTrue(canal.recibidos.isEmpty());
    }

    @Test void informaCuandoElServidorNoRespondeOCuandoNoHayDestino() {
        var canal = new CanalReportes();
        canal.acepta = false;
        assertTrue(control(new ReportesCampo("c1", canal, t -> 0L)).ejecutar(ComandoCampo.analizar("reportar CUAD-03 T-101 3"))
                .contains("NO registrado"));
        assertTrue(control(null).ejecutar(ComandoCampo.analizar("reportar CUAD-03 T-101 3")).contains("no estan disponibles"));
        assertTrue(control(null).ejecutar(ComandoCampo.analizar("reportes")).contains("1 fusible primario fundido (Alta)"));
    }

    @Test void canalDirectoLlegaAGestorReportesCampoYLosFallosNoLoBloquean() throws Exception {
        List<ReporteCampo> recibidos = new CopyOnWriteArrayList<>();
        try (var servidor = Util.initialize(); var cliente = Util.initialize()) {
            var adaptador = servidor.createObjectAdapterWithEndpoints("ReportesFalso", "tcp -h 127.0.0.1 -p 0");
            adaptador.add((Ingesta) (corrida, lote, current) -> lote.length, Util.stringToIdentity("Ingesta"));
            adaptador.add((GestorReportesCampo) (r, current) -> recibidos.add(r), Util.stringToIdentity("GestorReportesCampo"));
            adaptador.activate();
            var ingesta = IngestaPrx.uncheckedCast(cliente.stringToProxy(
                    servidor.proxyToString(adaptador.createProxy(Util.stringToIdentity("Ingesta")))));
            var directo = new CanalDirecto(ingesta, "c2");
            // el corte de red simulado afecta a los datagramas, no al reporte de la cuadrilla
            var conFallos = new CanalConFallos(directo, 0, 3600, 1.0, 0, 7);
            var reportes = new ReportesCampo("c2", conFallos, t -> 0L);
            String respuesta = reportes.enviar(reportes.armar("CUAD-01", "T-101", "MACRO-T-101",
                    CatalogoReportesCampo.porNumero("4")));
            assertTrue(respuesta.contains("registrado"), respuesta);
            assertEquals(1, recibidos.size());
            assertEquals("transformador sobrecargado", recibidos.get(0).tipoEvento);
            adaptador.destroy();
            assertFalse(directo.registrarReporte(reportes.armar("CUAD-01", "T-101", "MACRO-T-101",
                    CatalogoReportesCampo.porNumero("1"))));
        }
    }
}
