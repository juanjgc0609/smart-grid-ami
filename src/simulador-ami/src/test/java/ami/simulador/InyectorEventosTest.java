package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import ami.simulador.inyeccion.InyectorEventos;
import ami.simulador.inyeccion.RegistroInyecciones;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** (b) El InyectorEventos es reproducible con la misma semilla. */
class InyectorEventosTest {
    private static final List<String> CODIGOS = List.of("LAST_GASP", "TAMPER_ALARM");

    private static Lectura lectura(int i) {
        return new Lectura("SM-000" + (i % 3), "T-101", 1_000L * i, 120.0, 0.5, 100.0 + i, "NORMAL", 77L);
    }

    /** Pasa 2000 lecturas por un inyector nuevo y devuelve la secuencia de codigos resultante. */
    private static List<String> corrida(long semilla, RegistroInyecciones registro) {
        InyectorEventos inyector = new InyectorEventos(0.1, CODIGOS, semilla, List.of(), registro);
        List<String> codigos = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            codigos.add(inyector.aplicar(lectura(i), i).codigoEvento);
        }
        return codigos;
    }

    @Test
    void mismaSemillaMismasInyecciones() {
        RegistroInyecciones r1 = new RegistroInyecciones();
        RegistroInyecciones r2 = new RegistroInyecciones();
        List<String> a = corrida(123, r1);
        List<String> b = corrida(123, r2);
        assertEquals(a, b);
        assertEquals(r1.cantidad(), r2.cantidad());
        assertTrue(r1.cantidad() > 100 && r1.cantidad() < 300,
                "con p=0.1 sobre 2000 lecturas, cerca de 200: " + r1.cantidad());
        assertEquals(a.stream().filter(c -> !c.equals("NORMAL")).count(), r1.cantidad(), "cada cambio queda registrado");
    }

    @Test
    void otraSemillaOtrasInyecciones() {
        assertNotEquals(corrida(123, new RegistroInyecciones()), corrida(124, new RegistroInyecciones()));
    }

    @Test
    void noPisaEventosRealesDelDataset() {
        InyectorEventos inyector = new InyectorEventos(1.0, CODIGOS, 1, List.of(), new RegistroInyecciones());
        Lectura sag = new Lectura("SM-0001", "T-101", 1L, 100.0, 0.5, 10.0, "VOLTAGE_SAG", 5L);
        assertEquals("VOLTAGE_SAG", inyector.aplicar(sag, 0).codigoEvento);
    }

    @Test
    void eventoProgramadoSaleUnaVezDespuesDeSuSegundo() {
        RegistroInyecciones registro = new RegistroInyecciones();
        InyectorEventos inyector = new InyectorEventos(0.0, CODIGOS, 1,
                List.of(new InyectorEventos.Programado(5.0, "SM-0001", "LAST_GASP")), registro);
        Lectura l = new Lectura("SM-0001", "T-101", 1L, 100.0, 0.5, 10.0, "NORMAL", 5L);
        assertEquals("NORMAL", inyector.aplicar(l, 3.0).codigoEvento);
        assertEquals("LAST_GASP", inyector.aplicar(l, 6.0).codigoEvento);
        assertEquals("NORMAL", inyector.aplicar(l, 7.0).codigoEvento);
        assertEquals(1, registro.cantidad());
    }
    @Test
    void programadoEsperaNormalYNoInyectaEnMacro() {
        var registro = new RegistroInyecciones();
        var inyector = new InyectorEventos(1, List.of("LAST_GASP"),1,
                List.of(new InyectorEventos.Programado(0,"SM-1","LAST_GASP")),registro);
        Lectura real = new Lectura("SM-1","T-1",1,120,1,1,"TAMPER_ALARM",0);
        assertSame(real, inyector.aplicar(real,0));
        Lectura normal = new Lectura("SM-1","T-1",2,120,1,1,"NORMAL",0);
        Lectura inyectada = inyector.aplicar(normal,0);
        assertEquals("LAST_GASP",inyectada.codigoEvento);
        assertEquals("NORMAL",inyector.codigoOriginal(inyectada));
        assertEquals("INYECTADO_PROGRAMADO",inyector.origen(inyectada));
        inyector.excluir(java.util.Set.of("MACRO-T-1"));
        Lectura macro = new Lectura("MACRO-T-1","T-1",2,120,1,1,"NORMAL",0);
        assertSame(macro,inyector.aplicar(macro,10)); assertEquals(1,registro.cantidad());
    }
}
