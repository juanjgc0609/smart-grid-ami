package ami.comun.dataset;

/** Nombres de los archivos del dataset (los mismos en el real y en la muestra sintetica). */
public final class ArchivosDataset {
    public static final String CIRCUITOS = "circuitos.csv";
    public static final String TRANSFORMADORES = "transformadores.csv";
    public static final String MEDIDORES = "medidores.csv";
    public static final String CUADRILLAS = "eventos_cuadrillas.csv";
    public static final String REFERENCIA = "balance_mensual_referencia.csv";
    public static final String TELEMETRIA = "telemetria_ami_piloto.csv";
    /** Salidas de ConstructorIndice (van fuera de la carpeta del dataset). */
    public static final String INDICE = "indice_telemetria.csv";
    public static final String INDICE_RESUMEN = "indice_resumen.txt";

    private ArchivosDataset() { }
}
