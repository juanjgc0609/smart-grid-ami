package ami.simulador.fuente;

import SmartGrid.Lectura;
import java.io.IOException;

/**
 * Origen de las lecturas de UN dispositivo (medidor o macromedidor).
 * Cada llamada a siguiente() entrega la lectura del siguiente instante de medicion (cada 30 s de tiempo simulado).
 * No es seguro entre hilos: lo usa un solo emisor a la vez.
 */
public interface FuenteDispositivo extends AutoCloseable {
    String dispositivoId();

    /** Siguiente lectura (con tsEmision = 0; lo pone el emisor) o null cuando ya no hay mas. */
    Lectura siguiente() throws IOException;

    /** Libera recursos (el canal de archivo en el replay). Debe poder llamarse varias veces. */
    @Override
    void close();
}
