package ami.comun.persistencia;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Abre conexiones JDBC a PostgreSQL.
 * La URL y el usuario vienen de la configuracion (propiedades Bd.Url y Bd.Usuario del .cfg).
 * La clave se lee SOLO de la variable de entorno AMI_BD_CLAVE: nunca se escribe en archivos.
 * A la URL se le anade reWriteBatchedInserts=true si no lo trae: el driver junta los INSERT de un lote
 * en una sola sentencia (mucho mas rapido en la persistencia de lecturas).
 */
public class ConexionBD {

    public static final String VARIABLE_CLAVE = "AMI_BD_CLAVE";

    private final String url;
    private final String usuario;

    public ConexionBD(String url, String usuario) {
        if (url == null || url.isBlank() || usuario == null || usuario.isBlank()) {
            throw new IllegalArgumentException("Faltan Bd.Url o Bd.Usuario");
        }
        this.url = conReescrituraDeLotes(url);
        this.usuario = usuario;
    }

    /** Crea la conexion leyendo Bd.Url y Bd.Usuario de las propiedades de ICE del proceso. */
    public static ConexionBD desde(com.zeroc.Ice.Properties propiedades) {
        return new ConexionBD(propiedades.getProperty("Bd.Url"), propiedades.getProperty("Bd.Usuario"));
    }

    /** Tamano del grupo de conexiones: propiedad Bd.Grupo (por defecto RepositorioJdbc.TAMANO_GRUPO_POR_DEFECTO). */
    public static int tamanoGrupoDesde(com.zeroc.Ice.Properties propiedades) {
        return propiedades.getPropertyAsIntWithDefault("Bd.Grupo", RepositorioJdbc.TAMANO_GRUPO_POR_DEFECTO);
    }

    /** Anade reWriteBatchedInserts=true a la URL si no trae ya ese parametro. */
    static String conReescrituraDeLotes(String url) {
        if (url.contains("reWriteBatchedInserts")) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + "reWriteBatchedInserts=true";
    }

    /** La URL efectiva (para las pruebas y los mensajes). */
    String url() {
        return url;
    }

    /** Abre una conexion nueva (el que la pide debe cerrarla). */
    public Connection abrir() throws SQLException {
        String clave = System.getenv(VARIABLE_CLAVE);
        if (clave == null) {
            throw new SQLException("La variable de entorno " + VARIABLE_CLAVE + " no esta definida");
        }
        return DriverManager.getConnection(url, usuario, clave);
    }
}
