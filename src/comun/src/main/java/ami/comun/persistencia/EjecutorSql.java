package ami.comun.persistencia;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Ejecuta scripts .sql por JDBC, para no depender de tener psql instalado.
 * El driver de PostgreSQL acepta varias sentencias separadas por ';' en una sola llamada.
 *
 * Uso: java ami.comun.persistencia.EjecutorSql archivo1.sql [archivo2.sql ...]
 * Conexion por variables de entorno: AMI_BD_URL, AMI_BD_USUARIO y AMI_BD_CLAVE.
 */
public class EjecutorSql {

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("Uso: EjecutorSql <archivo.sql> [...]");
            System.exit(2);
        }
        String url = System.getenv("AMI_BD_URL");
        String usuario = System.getenv("AMI_BD_USUARIO");
        if (url == null || usuario == null) {
            System.err.println("Faltan las variables de entorno AMI_BD_URL y AMI_BD_USUARIO (y AMI_BD_CLAVE)");
            System.exit(2);
        }
        try (Connection c = new ConexionBD(url, usuario).abrir()) {
            for (String ruta : args) {
                String sql = new String(Files.readAllBytes(Paths.get(ruta)), StandardCharsets.UTF_8);
                try (Statement st = c.createStatement()) {
                    st.execute(sql);
                }
                System.out.println("Ejecutado: " + ruta);
            }
        }
    }
}
