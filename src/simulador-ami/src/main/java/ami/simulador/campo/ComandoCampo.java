package ami.simulador.campo;

import java.util.Locale;

/**
 * Analisis puro: no lee la consola ni modifica la corrida.
 * "reportar" lleva el tecnico en "tecnico", el transformador en "destino" y el numero del menu en "codigo".
 */
public record ComandoCampo(Tipo tipo, String destino, String codigo, String tecnico) {
    public enum Tipo { AYUDA, CODIGOS, ESTADO, SALIR, MEDIDOR, TRANSFORMADOR, TERMINAL, REPORTES, REPORTAR }

    public static final String AYUDA = "ayuda | codigos | estado | salir | "
            + "inyectar medidor <id> <codigo> | inyectar transformador <id> <codigo> | inyectar terminal <TP-id> <codigo> | "
            + "reportes | reportar <tecnico> <transformador> <numero del menu>";

    public ComandoCampo(Tipo tipo, String destino, String codigo) {
        this(tipo, destino, codigo, "");
    }

    public static ComandoCampo analizar(String linea) {
        if (linea == null || linea.isBlank()) throw new IllegalArgumentException("Comando vacio. " + AYUDA);
        String[] partes = linea.trim().split("\\s+");
        String verbo = partes[0].toLowerCase(Locale.ROOT);
        if (partes.length == 1) {
            Tipo tipo = switch (verbo) {
                case "ayuda" -> Tipo.AYUDA;
                case "codigos" -> Tipo.CODIGOS;
                case "estado" -> Tipo.ESTADO;
                case "salir" -> Tipo.SALIR;
                case "reportes" -> Tipo.REPORTES;
                default -> throw new IllegalArgumentException("Comando desconocido. " + AYUDA);
            };
            return new ComandoCampo(tipo, "", "");
        }
        if (verbo.equals("inyectar") && partes.length == 4) {
            Tipo tipo = switch (partes[1].toLowerCase(Locale.ROOT)) {
                case "medidor" -> Tipo.MEDIDOR;
                case "transformador" -> Tipo.TRANSFORMADOR;
                case "terminal" -> Tipo.TERMINAL;
                default -> throw new IllegalArgumentException("Destino esperado: medidor, transformador o terminal. " + AYUDA);
            };
            return new ComandoCampo(tipo, partes[2], partes[3].toUpperCase(Locale.ROOT));
        }
        if (verbo.equals("reportar") && partes.length == 4) {
            return new ComandoCampo(Tipo.REPORTAR, partes[2], partes[3], partes[1]);
        }
        throw new IllegalArgumentException("Sintaxis incorrecta. " + AYUDA);
    }
}
