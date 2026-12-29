package ami.comun.ice;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Apagado ordenado por la entrada estandar: la linea "salir" ejecuta la accion de apagado, UNA sola vez.
 * El fin de archivo (stdin cerrado, como cuando el servicio se lanza en segundo plano con nohup) NO apaga nada:
 * el hilo lector termina y el servicio sigue atendiendo.
 */
public final class ConsolaApagado {

    private ConsolaApagado() { }

    /** Lanza un hilo daemon que lee `entrada` linea a linea; devuelve el hilo para quien quiera esperarlo. */
    public static Thread iniciar(InputStream entrada, Runnable alSalir) {
        Thread t = new Thread(() -> leer(new BufferedReader(new InputStreamReader(entrada, StandardCharsets.UTF_8)),
                alSalir), "consola-apagado");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** Lee hasta "salir" (ejecuta alSalir una vez) o hasta EOF (no hace nada). */
    static void leer(BufferedReader lector, Runnable alSalir) {
        AtomicBoolean yaSalio = new AtomicBoolean(false);
        try {
            String linea;
            while ((linea = lector.readLine()) != null) {
                if (linea.trim().equalsIgnoreCase("salir")) {
                    if (yaSalio.compareAndSet(false, true)) {
                        alSalir.run();
                    }
                    return;
                }
            }
            // EOF: no se apaga
        } catch (IOException e) {
            // stdin roto: igual que EOF
        }
    }
}
