package ami.comun.estado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class TableroEstadoRestaurarTest {
    private static EstadoTransformador e(String id, EstadoOperativo s, long ts) {
        return new EstadoTransformador(id, "C", "Z1", s, "X", ts, 1L);
    }

    @Test
    void restauraSinNotificarYRespetaTsYDesconocidos() {
        List<EstadoTransformador> avisos = new ArrayList<>();
        TableroEstado t = new TableroEstado((o, c, f) -> avisos.addAll(Arrays.asList(c)));
        t.inicializar(new EstadoTransformador[] {e("T1", EstadoOperativo.Normal, 0), e("T2", EstadoOperativo.Normal, 100)});
        int n = t.restaurar(new EstadoTransformador[] {
            e("T1", EstadoOperativo.Critico, 5),          // restaura
            e("T2", EstadoOperativo.Alerta, 50),          // mas viejo que el actual: se ignora
            e("T9", EstadoOperativo.Alerta, 7)});         // no esta en la topologia: se ignora
        assertEquals(1, n);
        EstadoTransformador[] foto = t.consultar(new String[] {"Z1"});
        assertEquals(2, foto.length);
        assertEquals(EstadoOperativo.Critico, foto[0].estado);
        assertEquals(EstadoOperativo.Normal, foto[1].estado);
        assertTrue(avisos.isEmpty());
    }
}
