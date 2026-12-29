package ami.comun.persistencia;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Ejecuta un SELECT por archivo .sql y guarda el resultado en un CSV con cabecera (JDBC puro).
 * Complementa a EjecutorSql, que no imprime resultados.
 *
 * Uso: java ami.comun.persistencia.ConsultaSqlMain consulta1.sql salida1.csv [consulta2.sql salida2.csv ...]
 * Conexion por variables de entorno: AMI_BD_URL, AMI_BD_USUARIO y AMI_BD_CLAVE.
 */
public class ConsultaSqlMain {

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args.length % 2 != 0) {
            System.err.println("Uso: ConsultaSqlMain <consulta.sql> <salida.csv> [<consulta.sql> <salida.csv> ...]");
            System.exit(2);
        }
        String url = System.getenv("AMI_BD_URL");
        String usuario = System.getenv("AMI_BD_USUARIO");
        if (url == null || usuario == null) {
            System.err.println("Faltan las variables de entorno AMI_BD_URL y AMI_BD_USUARIO (y AMI_BD_CLAVE)");
            System.exit(2);
        }
        try (Connection c = new ConexionBD(url, usuario).abrir()) {
            // Solo lectura por codigo: el motor rechaza cualquier escritura aunque el .sql no sea un SELECT
            c.setAutoCommit(false);
            c.setReadOnly(true);
            for (int i = 0; i < args.length; i += 2) {
                String sql = new String(Files.readAllBytes(Paths.get(args[i])), StandardCharsets.UTF_8);
                // Validacion previa: ademas de setReadOnly, solo se ejecuta una sentencia SELECT o WITH
                String consulta = validarSoloLectura(sql);
                // Se escribe en un .tmp y se renombra al final: un fallo no deja un CSV parcial como evidencia
                Path destino = Paths.get(args[i + 1]);
                Path temporal = Paths.get(args[i + 1] + ".tmp");
                int filas;
                try (Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(consulta);
                     Writer w = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                    filas = escribirCsv(rs, w);
                } catch (SQLException | IOException | RuntimeException e) {
                    Files.deleteIfExists(temporal);
                    throw e;
                }
                Files.move(temporal, destino, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("Consulta " + args[i] + ": " + filas + " filas -> " + args[i + 1]);
            }
            c.rollback();                       // nada que confirmar: la conexion no escribio nada
        }
    }

    /**
     * Valida que el texto sea UNA sola sentencia de lectura y devuelve la consulta limpia.
     * Quita los comentarios "--" y un ";" final; rechaza (IllegalArgumentException) si queda otro ";"
     * o si no empieza por SELECT o WITH (sin distinguir mayusculas). No necesita base de datos.
     * LIMITACION: no distingue literales de texto ni comentarios de bloque; un ';' dentro de un literal o
     * de un comentario con barra-asterisco se rechaza, y un "--" dentro de un literal se corta. No es la defensa
     * real: la defensa es setReadOnly(true) en la conexion, que hace que el motor rechace cualquier escritura.
     */
    static String validarSoloLectura(String sql) {
        StringBuilder limpio = new StringBuilder();
        for (String linea : sql.split("\\R", -1)) {
            int comentario = linea.indexOf("--");
            if (comentario >= 0) {
                linea = linea.substring(0, comentario);
            }
            limpio.append(linea).append('\n');
        }
        String consulta = limpio.toString().strip();
        if (consulta.endsWith(";")) {
            consulta = consulta.substring(0, consulta.length() - 1).strip();
        }
        if (consulta.indexOf(';') >= 0) {
            throw new IllegalArgumentException("El archivo tiene mas de una sentencia (hay un ';' intermedio)");
        }
        String mayusculas = consulta.toUpperCase(Locale.ROOT);
        boolean empiezaBien = mayusculas.matches("(?s)^(SELECT|WITH)(\\s.*|\\(.*)");
        if (!empiezaBien) {
            throw new IllegalArgumentException("Solo se admiten consultas que empiecen por SELECT o WITH");
        }
        return consulta;
    }

    /** Escribe la cabecera y todas las filas del resultado; devuelve cuantas filas escribio. */
    static int escribirCsv(ResultSet rs, Writer w) throws SQLException, IOException {
        ResultSetMetaData meta = rs.getMetaData();
        int columnas = meta.getColumnCount();
        String[] celdas = new String[columnas];
        for (int i = 0; i < columnas; i++) {
            celdas[i] = meta.getColumnLabel(i + 1);
        }
        w.write(fila(celdas));
        int filas = 0;
        while (rs.next()) {
            for (int i = 0; i < columnas; i++) {
                celdas[i] = rs.getString(i + 1);          // null queda como celda vacia
            }
            w.write(fila(celdas));
            filas++;
        }
        return filas;
    }

    /** Una fila CSV terminada en salto de linea. */
    static String fila(String[] celdas) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < celdas.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(celda(celdas[i]));
        }
        return sb.append('\n').toString();
    }

    /** null -> vacio; con coma, comillas o salto de linea se encierra entre comillas y se duplican las comillas. */
    static String celda(String valor) {
        if (valor == null) {
            return "";
        }
        if (valor.indexOf(',') < 0 && valor.indexOf('"') < 0 && valor.indexOf('\n') < 0 && valor.indexOf('\r') < 0) {
            return valor;
        }
        return '"' + valor.replace("\"", "\"\"") + '"';
    }
}
