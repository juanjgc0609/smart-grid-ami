package ami.dist.eventos;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.dominio.MapaTopologia;
import ami.comun.eventos.*;
import org.junit.jupiter.api.*;

/** R1.3 -> R4.2 en la distribuida: C7 guarda el reporte y publica la alarma por PublicadorEstado (C9). */
@Timeout(20)
class GestorReportesCampoTest {
    static ReporteCampo reporte(String tipo) { return new ReporteCampo("REP-1",1_000,"CUAD-01","T","MACRO",tipo,"Alta","REGISTRADO",5); }

    @Test void reporteSeGuardaYSePublicaComoCambioDeEstado() throws Exception {
        try(var e=new ProcesadorTest.Entorno()) {
            var reglas=new ReglasEstado(new MapaTopologia(ProcesadorTest.topologia()),new CodigosEvento(),300000);
            var gestor=new GestorReportesCampoI(e.memoria,reglas,e.publicador);
            gestor.registrarReporte(reporte("acometida adulterada"),null);
            gestor.registrarReporte(reporte("acometida adulterada"),null);   // reenvio: no hay segundo cambio
            assertEquals(1,e.memoria.reportesGuardados());
            assertTrue(e.publicador.publicarPendientes());
            assertEquals(1,e.publicados.size());
            var cambio=e.publicados.get(0)[0];
            assertEquals("T",cambio.transformerId);
            assertEquals(EstadoOperativo.Critico,cambio.estado);
            assertEquals("CAMPO:acometida adulterada",cambio.ultimoEvento);
            assertEquals(EstadoOperativo.Critico,e.memoria.estadosGuardados().get("T").estado);
            assertTrue(e.publicador.publicarPendientes());
            assertEquals(1,e.publicados.size());
        }
    }

    @Test void sinReglasSoloPersiste() throws Exception {
        try(var e=new ProcesadorTest.Entorno()) {
            new GestorReportesCampoI(e.memoria).registrarReporte(reporte("fusible primario fundido"),null);
            assertEquals(1,e.memoria.reportesGuardados());
            assertTrue(e.publicador.publicarPendientes());
            assertTrue(e.publicados.isEmpty());
            assertThrows(ErrorAmi.class,()->new GestorReportesCampoI(e.memoria).registrarReporte(new ReporteCampo("",0,"","","","","","",0),null));
        }
    }
}
