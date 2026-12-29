package ami.monolito;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Apagado ordenado por la entrada estandar: la linea "salir" ejecuta la accion de apagado.
 * El fin de archivo (stdin cerrado, como cuando se lanza en segundo plano) NO apaga el servidor:
 * el hilo lector simplemente termina.
 */
public final class LectorComandos {

    private LectorComandos() { }

    /** Lanza un hilo (daemon) que lee `entrada` linea a linea; devuelve el hilo para quien quiera esperarlo. */
    public static Thread iniciar(InputStream entrada, Runnable alSalir) {
        Thread t = new Thread(() -> leer(new BufferedReader(new InputStreamReader(entrada, StandardCharsets.UTF_8)),
                alSalir), "lector-comandos");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** Lee hasta "salir" (ejecuta alSalir) o hasta EOF (no hace nada). */
    static void leer(BufferedReader lector, Runnable alSalir) {
        try {
            String linea;
            while ((linea = lector.readLine()) != null) {
                if (linea.trim().equalsIgnoreCase("salir")) {
                    alSalir.run();
                    return;
                }
            }
            // EOF: no se apaga; el servidor sigue atendiendo
        } catch (IOException e) {
            // stdin roto: igual que EOF
        }
    }
}
