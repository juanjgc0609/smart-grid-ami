package ami.dist.estado;
import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.estado.TableroEstado;
import ami.comun.persistencia.RepositorioMemoria;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class RecuperacionEstadoTest {
    static EstadoTransformador e(String id,EstadoOperativo s,long ts) { return new EstadoTransformador(id,"C","Z1",s,"X",ts,1); }
    @Test void reinicioRecuperaEstadoGuardado() throws Exception {
        var repo=new RepositorioMemoria();
        repo.guardarEstados(new EstadoTransformador[]{e("T1",EstadoOperativo.Critico,50),e("DESCONOCIDO",EstadoOperativo.Alerta,9)});
        var avisos=new ArrayList<EstadoTransformador>();
        var tablero=new TableroEstado((o,c,f)->avisos.addAll(java.util.Arrays.asList(c)));
        tablero.inicializar(new EstadoTransformador[]{e("T1",EstadoOperativo.Normal,0),e("T2",EstadoOperativo.Normal,0)});
        assertEquals(1,RecuperacionEstado.recuperar(tablero,repo::obtenerEstados,0));
        var foto=tablero.consultar(new String[]{"Z1"});
        assertEquals(2,foto.length);
        assertEquals(EstadoOperativo.Critico,foto[0].estado);
        assertEquals(EstadoOperativo.Normal,foto[1].estado);
        assertTrue(avisos.isEmpty());
    }
    @Test void falloOVacioArrancaDesdeTopologia() {
        var tablero=new TableroEstado((o,c,f)->{});
        tablero.inicializar(new EstadoTransformador[]{e("T1",EstadoOperativo.Normal,0)});
        assertEquals(0,RecuperacionEstado.recuperar(tablero,()->{ throw new ErrorAmi("caido"); },0));
        assertEquals(0,RecuperacionEstado.recuperar(tablero,new RepositorioMemoria()::obtenerEstados,0));
        assertEquals(EstadoOperativo.Normal,tablero.consultar(new String[]{"Z1"})[0].estado);
    }
}
