package ami.simulador.campo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Solo lectura de consola. El controlador valida y encola las inyecciones (nunca se envian lecturas desde este hilo);
 * el reporte de la cuadrilla (R1.3) es la unica llamada remota que sale de aqui, una por comando.
 */
public final class TerminalCampo implements Runnable {
    private final BufferedReader entrada;
    private final PrintStream salida;
    private final BooleanSupplier detenido;
    private final Function<ComandoCampo, String> ejecutar;

    public TerminalCampo(Reader entrada, PrintStream salida, BooleanSupplier detenido,
                         Function<ComandoCampo, String> ejecutar) {
        this.entrada = new BufferedReader(entrada);
        this.salida = salida;
        this.detenido = detenido;
        this.ejecutar = ejecutar;
    }

    @Override public void run() {
        salida.println("[campo] " + ComandoCampo.AYUDA);
        try {
            while (!detenido.getAsBoolean()) {
                String linea = entrada.readLine();
                if (linea == null) {
                    salida.println("[campo] Fin de entrada; la corrida continua.");
                    return;
                }
                if (detenido.getAsBoolean()) return;
                if (linea.isBlank()) continue;
                try {
                    salida.println("[campo] " + ejecutar.apply(ComandoCampo.analizar(linea)));
                } catch (RuntimeException e) {
                    salida.println("[campo] Error: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            salida.println("[campo] No se pudo leer la entrada; la corrida continua: " + e.getMessage());
        }
        // No se cierra System.in: pertenece al proceso, no a este lector.
    }
}
