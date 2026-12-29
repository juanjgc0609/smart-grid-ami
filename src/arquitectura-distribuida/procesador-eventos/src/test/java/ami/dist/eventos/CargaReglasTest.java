package ami.dist.eventos;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.dominio.MapaTopologia;
import ami.comun.eventos.*;
import ami.comun.persistencia.RepositorioMemoria;
import org.junit.jupiter.api.Test;

/** Al arrancar, las reglas parten del estado guardado en el repositorio (tolerancia a fallos). */
class CargaReglasTest {
    @Test
    void reglasArrancanConElEstadoGuardado() throws ErrorAmi {
        var repo=new RepositorioMemoria();
        repo.guardarEstados(new EstadoTransformador[]{new EstadoTransformador("T","C","Z",EstadoOperativo.SinServicio,"LAST_GASP",50,51)});
        var reglas=new ReglasEstado(new MapaTopologia(ProcesadorTest.topologia()),new CodigosEvento(),1000);
        assertEquals(1,ServidorEventos.cargarReglas(reglas,repo,0));
        assertEquals(EstadoOperativo.SinServicio,reglas.estadoActual("T"));
        var c=reglas.aplicar(java.util.List.of(),java.util.List.of(new Lectura("M","T",1050,120,1,1,"NORMAL",1)));
        assertEquals(EstadoOperativo.Normal,c.get(0).estado);
    }
}
