package ami.comun.eventos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Circuito;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.Medidor;
import SmartGrid.ReporteCampo;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.dominio.MapaTopologia;
import ami.comun.eventos.CodigosEvento.Categoria;
import java.util.List;
import org.junit.jupiter.api.Test;

/** R1.3 -> R4.2: el reporte de una cuadrilla se vuelve alarma con las mismas reglas que los eventos de medidor. */
class AlarmaReporteCampoTest {

    private static final long VENTANA = 1000;

    private static ReglasEstado reglas() {
        Topologia t = new Topologia(
                new Circuito[] {new Circuito("MT-01", "Circuito 1", "SUB-1", "Zona A", 13.2)},
                new Transformador[] {new Transformador("T-101", "MT-01", "MACRO-T-101", 75, 0, 0, "b")},
                new Medidor[] {new Medidor("SM-0001", "T-101", "Residencial", 0, 0, 2)});
        return new ReglasEstado(new MapaTopologia(t), new CodigosEvento(), VENTANA);
    }

    private static ReporteCampo reporte(String transformador, String tipo, long fechaHora) {
        return new ReporteCampo("REP-1", fechaHora, "CUAD-03", transformador, "MACRO-T-101", tipo, "Alta", "REGISTRADO", 99);
    }

    private static List<EstadoTransformador> aplicar(ReglasEstado reglas, ReporteCampo r) {
        return reglas.aplicarReporte(AlarmaReporteCampo.evento(r), AlarmaReporteCampo.categoria(r.tipoEvento));
    }

    @Test
    void categoriaSaleDelTipoReportado() {
        assertEquals(Categoria.CORTE, AlarmaReporteCampo.categoria("fusible primario fundido"));
        assertEquals(Categoria.FRAUDE, AlarmaReporteCampo.categoria("Acometida ADULTERADA"));
        assertEquals(Categoria.FRAUDE, AlarmaReporteCampo.categoria("manipulación del medidor"));
        assertEquals(Categoria.SOBRECARGA, AlarmaReporteCampo.categoria("transformador sobrecargado"));
        assertEquals(Categoria.CAIDA_TENSION, AlarmaReporteCampo.categoria("caída de tensión"));
        assertEquals(Categoria.DESCONOCIDO, AlarmaReporteCampo.categoria("aceite dielectrico degradado"));
        assertEquals(Categoria.DESCONOCIDO, AlarmaReporteCampo.categoria(null));
    }

    @Test
    void eventoLlevaElReporteConLaHoraDelHecho() {
        EventoRed e = AlarmaReporteCampo.evento(reporte("T-101", " fusible primario fundido ", 5_000));
        assertEquals("T-101", e.transformerId);
        assertEquals(5_000, e.tsMedicion);
        assertEquals(99, e.tsEmision);
        assertEquals("CAMPO:fusible primario fundido", e.codigoEvento);
        assertEquals("CORTE", e.categoria);
        assertEquals(Categoria.CORTE.prioridad, e.prioridad);
        assertEquals("REP-1", e.idMensaje);
    }

    @Test
    void reporteSubeElEstadoYNoSeRepite() {
        ReglasEstado reglas = reglas();
        List<EstadoTransformador> cambios = aplicar(reglas, reporte("T-101", "acometida adulterada", 5_000));
        assertEquals(1, cambios.size());
        assertEquals(EstadoOperativo.Critico, cambios.get(0).estado);
        assertEquals("CAMPO:acometida adulterada", cambios.get(0).ultimoEvento);
        assertEquals("MT-01", cambios.get(0).circuitId);
        assertTrue(aplicar(reglas, reporte("T-101", "acometida adulterada", 5_000)).isEmpty());   // reenvio
        assertTrue(aplicar(reglas, reporte("T-101", "transformador sobrecargado", 5_100)).isEmpty()); // menos grave
        assertEquals(EstadoOperativo.SinServicio,
                aplicar(reglas, reporte("T-101", "fusible primario fundido", 5_200)).get(0).estado);
    }

    @Test
    void transformadorDesconocidoSeIgnora() {
        ReglasEstado reglas = reglas();
        assertTrue(aplicar(reglas, reporte("T-999", "fusible primario fundido", 5_000)).isEmpty());
        assertEquals(1, reglas.eventosIgnorados());
    }

    @Test
    void seNormalizaConLaVentanaComoUnEventoDeMedidor() {
        ReglasEstado reglas = reglas();
        aplicar(reglas, reporte("T-101", "transformador sobrecargado", 5_000));
        Lectura normal = new Lectura("SM-0001", "T-101", 5_000 + VENTANA / 2, 1, 1, 1, "NORMAL", 1);
        assertTrue(reglas.aplicar(List.of(), List.of(normal)).isEmpty());      // dentro de la ventana: sigue en Alerta
        Lectura despues = new Lectura("SM-0001", "T-101", 5_000 + VENTANA, 1, 1, 1, "NORMAL", 1);
        assertEquals(EstadoOperativo.Normal, reglas.aplicar(List.of(), List.of(despues)).get(0).estado);
    }
}
