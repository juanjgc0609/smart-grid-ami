package ami.comun.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ConsolaApagadoTest {

    private static int ejecutar(String entrada) throws InterruptedException {
        AtomicInteger apagados = new AtomicInteger();
        Thread t = ConsolaApagado.iniciar(new ByteArrayInputStream(entrada.getBytes(StandardCharsets.UTF_8)),
                apagados::incrementAndGet);
        t.join();
        return apagados.get();
    }

    @Test
    void salirApagaUnaSolaVezAunqueSeEscribaDosVeces() throws Exception {
        assertEquals(1, ejecutar("hola\nsalir\nsalir\n"));
    }

    @Test
    void salirSeReconoceSinImportarMayusculasNiEspacios() throws Exception {
        assertEquals(1, ejecutar("  SALIR  \n"));
    }

    @Test
    void finDeArchivoNoApaga() throws Exception {
        assertEquals(0, ejecutar(""));
        assertEquals(0, ejecutar("otra cosa\nmas texto\n"));
    }
}
