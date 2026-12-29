package ami.comun.persistencia;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Apoyo para las pruebas de integracion. Solo se ejecutan si estan definidas
 * AMI_BD_URL_PRUEBA, AMI_BD_USUARIO_PRUEBA y AMI_BD_CLAVE; usar una base de datos DESECHABLE de pruebas,
 * porque crea el esquema (01_esquema.sql) y escribe filas con identificadores de prueba.
 * Todos los ids de prueba empiezan por "TST-" (usuarios: "tst-"): limpiarPrueba borra solo esas filas,
 * asi cada prueba parte de un estado conocido y no depende del orden de ejecucion.
 */
final class BdPrueba {

    private BdPrueba() { }

    /** Omite la prueba si faltan las variables de entorno. */
    static ConexionBD conexionOOmitir() {
        String url = System.getenv("AMI_BD_URL_PRUEBA");
        String usuario = System.getenv("AMI_BD_USUARIO_PRUEBA");
        String clave = System.getenv("AMI_BD_CLAVE");
        assumeTrue(url != null && usuario != null && clave != null,
                "Prueba de integracion omitida: faltan AMI_BD_URL_PRUEBA, AMI_BD_USUARIO_PRUEBA o AMI_BD_CLAVE");
        return new ConexionBD(url, usuario);
    }

    /** URL y usuario de la base de pruebas (las pruebas que necesitan una conexion propia). */
    static String urlPrueba() {
        return System.getenv("AMI_BD_URL_PRUEBA");
    }

    static String usuarioPrueba() {
        return System.getenv("AMI_BD_USUARIO_PRUEBA");
    }

    /** Borra todas las filas de prueba (ids TST-...). El orden respeta las claves foraneas. */
    static void limpiarPrueba(ConexionBD bd) throws SQLException {
        ejecutar(bd, "DELETE FROM telemetria.lectura WHERE id_corrida LIKE 'TST-%';"
                + "DELETE FROM telemetria.evento WHERE id_corrida LIKE 'TST-%';"
                + "DELETE FROM telemetria.inbox_mensaje WHERE id_corrida LIKE 'TST-%';"
                + "DELETE FROM telemetria.estado_transformador WHERE transformer_id LIKE 'TST-%';"
                + "DELETE FROM telemetria.reporte_campo WHERE id_reporte LIKE 'TST-%';"
                + "DELETE FROM telemetria.corrida_analitica WHERE id_corrida LIKE 'TST-%';"   // borra sus balances en cascada
                + "DELETE FROM telemetria.balance_referencia WHERE transformer_id LIKE 'TST-%';"
                + "DELETE FROM topologia.medidor WHERE meter_id LIKE 'TST-%';"
                + "DELETE FROM topologia.transformador WHERE transformer_id LIKE 'TST-%';"
                + "DELETE FROM topologia.circuito WHERE circuit_id LIKE 'TST-%';"
                + "DELETE FROM seguridad.usuario WHERE usuario LIKE 'tst-%'");               // borra sus zonas en cascada
    }

    /** Ejecuta 01_esquema.sql (idempotente). El directorio de trabajo de Gradle es proyecto/src/comun. */
    static void crearEsquema(ConexionBD bd) throws Exception {
        Path sql = Paths.get("..", "sql", "01_esquema.sql");
        String texto = new String(Files.readAllBytes(sql), StandardCharsets.UTF_8);
        try (Connection c = bd.abrir(); Statement st = c.createStatement()) {
            st.execute(texto);
        }
    }

    /** Devuelve el primer numero de una consulta (por ejemplo un count). */
    static long contar(ConexionBD bd, String sql) throws SQLException {
        try (Connection c = bd.abrir(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static void ejecutar(ConexionBD bd, String sql) throws SQLException {
        try (Connection c = bd.abrir(); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
