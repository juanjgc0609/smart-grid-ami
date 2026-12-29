package ami.cliente.modelo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import ami.cliente.falso.ServidorFalso;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

// Pruebas del Modelo (MVC): foto inicial, cambios, alertas y contadores.
class ModeloRedTest {

    private static EstadoTransformador est(String id, String zona, EstadoOperativo e, long ts) {
        return ServidorFalso.estado(id, "MT-01", zona, e, e.name(), ts, ts);
    }

    private static class OyenteGrabador implements OyenteModelo {
        final List<Integer> fotos = new ArrayList<>();
        final List<EstadoTransformador> alertas = new ArrayList<>();

        @Override
        public void fotoAplicada(int transformadores) {
            fotos.add(transformadores);
        }

        @Override
        public void alertaNueva(EstadoTransformador alerta) {
            alertas.add(alerta);
        }
    }

    @Test
    void laFotoInicialLlenaElModeloYAvisaAlOyente() {
        ModeloRed m = new ModeloRed(5);
        OyenteGrabador o = new OyenteGrabador();
        m.agregarOyente(o);
        assertFalse(m.hayFoto());
        m.aplicarFoto(new EstadoTransformador[] {
            est("T-1", "Z1", EstadoOperativo.Normal, 10), est("T-2", "Z1", EstadoOperativo.Normal, 10)});
        assertTrue(m.hayFoto());
        assertEquals(2, m.cantidad());
        assertEquals(List.of(2), o.fotos);
        assertEquals(1, m.fotosRecibidas());
        assertEquals(2, m.estadosEnFotos());
    }

    @Test
    void unCambioCriticoGeneraAlertaYActualizaElEstado() {
        ModeloRed m = new ModeloRed(5);
        OyenteGrabador o = new OyenteGrabador();
        m.agregarOyente(o);
        m.aplicarFoto(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Normal, 10)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Critico, 20)});
        assertEquals(EstadoOperativo.Critico, m.obtener("T-1").estado);
        assertEquals(1, o.alertas.size());
        assertEquals(1, m.ultimasAlertas().size());
        assertEquals(1, m.cambiosAplicados());
        assertEquals(1, m.cambiosRecibidos());
    }

    @Test
    void unCambioAAlertaNoEsAlertaCritica() {
        ModeloRed m = new ModeloRed(5);
        m.aplicarFoto(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Normal, 10)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Alerta, 20)});
        assertTrue(m.ultimasAlertas().isEmpty());
        assertEquals(EstadoOperativo.Alerta, m.obtener("T-1").estado);
    }

    @Test
    void unCambioMasViejoSeIgnora() {
        ModeloRed m = new ModeloRed(5);
        m.aplicarFoto(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Critico, 50)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Normal, 40)});
        assertEquals(EstadoOperativo.Critico, m.obtener("T-1").estado);
        assertEquals(1, m.cambiosIgnorados());
        assertEquals(0, m.cambiosAplicados());
    }

    @Test
    void losCambiosAnterioresALaFotoSeGuardanYSeAplicanDespues() {
        ModeloRed m = new ModeloRed(5);
        m.aplicarCambios(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Critico, 30)});
        assertNull(m.obtener("T-1"));                       // aun no hay foto
        assertEquals(1, m.cambiosRecibidos());
        m.aplicarFoto(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Normal, 10)});
        assertEquals(EstadoOperativo.Critico, m.obtener("T-1").estado);   // el cambio pendiente gana: es mas nuevo
        assertEquals(1, m.cambiosAplicados());
        assertEquals(1, m.ultimasAlertas().size());                       // Normal -> Critico genera alerta
        assertEquals("T-1", m.ultimasAlertas().get(0).transformerId);
    }

    @Test
    void laFotoNoRetrocedeEnElTiempo() {
        ModeloRed m = new ModeloRed(5);
        m.aplicarFoto(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Normal, 10)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Critico, 30)});
        m.aplicarFoto(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Normal, 10)});   // foto vieja
        assertEquals(EstadoOperativo.Critico, m.obtener("T-1").estado);
    }

    @Test
    void laFotoCuentaLosCriticosQueYaTraia() {
        ModeloRed m = new ModeloRed(5);
        m.aplicarFoto(new EstadoTransformador[] {
            est("T-1", "Z1", EstadoOperativo.Critico, 10), est("T-2", "Z1", EstadoOperativo.SinServicio, 10),
            est("T-3", "Z1", EstadoOperativo.Normal, 10)});
        assertEquals(3, m.estadosEnFotos());
        assertEquals(2, m.criticosEnFotos());
    }

    @Test
    void lasAlertasTienenTopeYLaMasRecientePrimero() {
        ModeloRed m = new ModeloRed(2);
        m.aplicarFoto(new EstadoTransformador[] {
            est("T-1", "Z1", EstadoOperativo.Normal, 1), est("T-2", "Z1", EstadoOperativo.Normal, 1),
            est("T-3", "Z1", EstadoOperativo.Normal, 1)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-1", "Z1", EstadoOperativo.Critico, 2)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-2", "Z1", EstadoOperativo.Critico, 3)});
        m.aplicarCambios(new EstadoTransformador[] {est("T-3", "Z1", EstadoOperativo.Critico, 4)});
        List<EstadoTransformador> a = m.ultimasAlertas();
        assertEquals(2, a.size());
        assertEquals("T-3", a.get(0).transformerId);
        assertEquals("T-2", a.get(1).transformerId);
    }

    @Test
    void contadoresResumenYFiltroPorZona() {
        ModeloRed m = new ModeloRed(5);
        m.aplicarFoto(new EstadoTransformador[] {
            est("T-1", "Zona A", EstadoOperativo.Normal, 1), est("T-2", "Zona A", EstadoOperativo.Critico, 1),
            est("T-3", "Zona B", EstadoOperativo.Normal, 1)});
        assertEquals(2, m.contadores().get(EstadoOperativo.Normal));
        assertEquals(1, m.contadores().get(EstadoOperativo.Critico));
        assertEquals(0, m.contadores().get(EstadoOperativo.Alerta));
        assertEquals(2, m.resumenPorCircuito().size());          // (zona, circuito): Zona A y Zona B
        assertEquals(2, m.transformadores("zona a").size());
        assertEquals(1, m.transformadores("T-3").size());
        assertEquals(3, m.transformadores("").size());
    }
}
