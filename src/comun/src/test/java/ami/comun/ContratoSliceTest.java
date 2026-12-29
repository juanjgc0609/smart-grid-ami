package ami.comun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import SmartGrid.Lectura;
import SmartGrid.RepositorioDatosRed;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.TareaBalance;
import com.zeroc.Ice.Current;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

// Comprueba que el codigo generado desde ami.ice y JUnit funcionan, y los 3 cambios de la oleada 0
public class ContratoSliceTest {
    @Test
    void construyeLectura() {
        Lectura l = new Lectura("SM-0001", "T-101", 1L, 119.6, 0.863, 4411.13, "NORMAL", 2L);
        assertEquals("SM-0001", l.meterId);
        assertEquals("NORMAL", l.codigoEvento);
    }

    @Test
    void tareaBalanceTraeElMetodoDeEnergia() {
        TareaBalance t = new TareaBalance();
        t.metodoEnergia = "ULTIMA_MENOS_PRIMERA";
        assertEquals("ULTIMA_MENOS_PRIMERA", t.metodoEnergia);
    }

    @Test
    void repositorioTieneConsultarBalanceYGuardarResultadoConInicio() throws Exception {
        Method consultar = RepositorioDatosRed.class.getMethod("consultarBalance", String.class, int.class, Current.class);
        assertNotNull(consultar);
        Method guardar = RepositorioDatosRed.class.getMethod("guardarResultado", ResultadoAnalitica.class, long.class, Current.class);
        assertNotNull(guardar);
    }
}
