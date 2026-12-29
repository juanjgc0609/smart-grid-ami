package ami.comun.persistencia;

import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.Topologia;
import ami.comun.csv.LectorReferenciaCsv;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.ArchivosDataset;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Carga a PostgreSQL la topologia (circuitos, transformadores, medidores) y el balance de referencia.
 * Es idempotente (upsert): se puede ejecutar varias veces. NO carga la telemetria.
 *
 * Uso: java ami.comun.persistencia.CargadorDatos &lt;carpeta-del-dataset&gt;
 * Conexion por variables de entorno: AMI_BD_URL, AMI_BD_USUARIO y AMI_BD_CLAVE.
 */
public class CargadorDatos {

    /** Conteos de lo cargado, para imprimirlos y probarlos. */
    public static final class Conteos {
        public final int circuitos;
        public final int transformadores;
        public final int medidores;
        public final int referencia;

        Conteos(int circuitos, int transformadores, int medidores, int referencia) {
            this.circuitos = circuitos;
            this.transformadores = transformadores;
            this.medidores = medidores;
            this.referencia = referencia;
        }

        @Override
        public String toString() {
            return "circuitos=" + circuitos + " transformadores=" + transformadores
                    + " medidores=" + medidores + " balance_referencia=" + referencia;
        }
    }

    /** Lee los CSV de la carpeta y los guarda con el repositorio. */
    public static Conteos cargar(Path carpeta, RepositorioJdbc repositorio) throws ErrorAmi {
        Topologia topologia = LectorTopologiaCsv.leer(carpeta);
        repositorio.cargarTopologia(topologia);
        List<BalanceTransformador> referencia =
                LectorReferenciaCsv.leer(carpeta.resolve(ArchivosDataset.REFERENCIA));
        repositorio.cargarReferencia(referencia);
        return new Conteos(topologia.circuitos.length, topologia.transformadores.length,
                topologia.medidores.length, referencia.size());
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("Uso: CargadorDatos <carpeta-del-dataset>");
            System.exit(2);
        }
        String url = System.getenv("AMI_BD_URL");
        String usuario = System.getenv("AMI_BD_USUARIO");
        if (url == null || usuario == null) {
            System.err.println("Faltan las variables de entorno AMI_BD_URL y AMI_BD_USUARIO (y AMI_BD_CLAVE)");
            System.exit(2);
        }
        RepositorioJdbc repositorio = new RepositorioJdbc(new ConexionBD(url, usuario), 1);
        try {
            Conteos conteos = cargar(Paths.get(args[0]), repositorio);
            System.out.println("Cargado: " + conteos);
        } finally {
            repositorio.cerrar();
        }
    }
}
