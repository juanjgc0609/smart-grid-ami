package ami.dist.repositorio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.Circuito;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.Medidor;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.consulta.CalculadorIndices;
import ami.comun.dominio.MapaTopologia;
import ami.comun.persistencia.RepositorioMemoria;
import org.junit.jupiter.api.Test;

/** R14: el RealSubject (ConsultaExternaI) revisa la zona por su cuenta, aunque acceso ya lo haya hecho. */
class ConsultaExternaITest {

    private static ConsultaExternaI crear(RepositorioMemoria repo) {
        Topologia t = new Topologia(new Circuito[] {new Circuito("C1", "c", "S", "Z1", 13.2)},
                new Transformador[] {new Transformador("T1", "C1", "MM1", 100, 0, 0, "b")}, new Medidor[0]);
        repo.cargarTopologia(t);
        return new ConsultaExternaI(new CalculadorIndices(repo, new MapaTopologia(t), null));
    }

    @Test
    void zonaFueraDeLaCredencialSeDeniega() throws Exception {
        ConsultaExternaI consulta = crear(new RepositorioMemoria());
        Credencial c = new Credencial("t", new String[] {"Z1"});
        assertThrows(AccesoDenegado.class, () -> consulta.consultarIndices(c, "Z2", 1, 12, null));
        assertThrows(AccesoDenegado.class, () -> consulta.consultarHistorialConsumo(c, "Z2", 1, 12, null));
        assertEquals(0, consulta.consultas());
    }

    @Test
    void zonaPropiaDevuelveSoloSusFilas() throws Exception {
        RepositorioMemoria repo = new RepositorioMemoria();
        ConsultaExternaI consulta = crear(repo);
        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = "c1";
        r.porTransformador = new BalanceTransformador[] {
            new BalanceTransformador("T1", "C1", 2, 100, 90, 10, 10, "NORMAL", 1, 1, 0)};
        repo.guardarResultado(r);
        Credencial c = new Credencial("t", new String[] {"Z1"});
        assertEquals(1, consulta.consultarIndices(c, "Z1", 1, 12, null).length);
        assertEquals(1, consulta.consultas());
    }

    @Test
    void sinCorridaDaErrorAmi() {
        ConsultaExternaI consulta = crear(new RepositorioMemoria());
        Credencial c = new Credencial("t", new String[] {"Z1"});
        assertThrows(ErrorAmi.class, () -> consulta.consultarIndices(c, "Z1", 1, 12, null));
    }
}
