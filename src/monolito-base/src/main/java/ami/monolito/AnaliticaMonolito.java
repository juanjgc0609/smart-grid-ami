package ami.monolito;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.ServicioAnalitica;
import ami.comun.analitica.ConfigAnalitica;
import ami.comun.analitica.EjecutorSecuencial;
import ami.comun.analitica.ValidadorReferencia;
import ami.comun.csv.LectorCuadrillasCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import ami.comun.persistencia.RepositorioDatos;
import ami.comun.seguridad.ControlAcceso;
import com.zeroc.Ice.Current;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Analitica del monolito (R7): servant de ServicioAnalitica. Corre TODO en el hilo que atiende la llamada,
 * tarea tras tarea, con EjecutorSecuencial (sin Master-Worker). Mientras dura, ese hilo ICE queda ocupado:
 * es parte de lo que mide la linea base. El indice y las cuadrillas se cargan la primera vez que se piden.
 */
public class AnaliticaMonolito implements ServicioAnalitica {

    private final ControlAcceso control;
    private final RepositorioDatos repositorio;
    private final MapaTopologia mapa;
    private final ConfigAnalitica config;
    private final Path carpetaDataset;
    private final Path carpetaIndice;
    private final double toleranciaKwh;     // Ami.ToleranciaKwh: diferencia maxima de energia para que una fila cuadre

    private final AtomicLong contadorCorridas = new AtomicLong();

    private IndiceTelemetria indice;                    // se carga una vez (protegido por "this")
    private List<ReporteCampo> cuadrillas;

    public AnaliticaMonolito(ControlAcceso control, RepositorioDatos repositorio, MapaTopologia mapa,
                             ConfigAnalitica config, Path carpetaDataset, Path carpetaIndice, double toleranciaKwh) {
        if (!(toleranciaKwh >= 0) || Double.isInfinite(toleranciaKwh)) {
            throw new IllegalArgumentException("Ami.ToleranciaKwh debe ser un numero finito >= 0, no " + toleranciaKwh);
        }
        this.control = control;
        this.repositorio = repositorio;
        this.mapa = mapa;
        this.config = config;
        this.carpetaDataset = carpetaDataset;
        this.carpetaIndice = carpetaIndice;
        this.toleranciaKwh = toleranciaKwh;
    }

    @Override
    public ResultadoAnalitica ejecutarBalanceAnual(Credencial c, ParametrosAnalitica p, Current current)
            throws AccesoDenegado, ErrorAmi {
        control.exigir(c, Rol.Analista);
        if (p == null) {
            throw new ErrorAmi("faltan los parametros de la analitica");
        }
        // el contador evita que dos corridas en el mismo milisegundo compartan idCorrida
        String idCorrida = "monolito-" + System.currentTimeMillis() + "-" + contadorCorridas.incrementAndGet();
        long inicioMs = System.currentTimeMillis();
        ResultadoAnalitica r;
        IndiceTelemetria idx;
        List<ReporteCampo> cuadr;
        try {
            synchronized (this) {
                cargarDatos();
                idx = indice;
                cuadr = cuadrillas;
            }
            r = EjecutorSecuencial.ejecutar(carpetaDataset.resolve(ArchivosDataset.TELEMETRIA), mapa, idx,
                    cuadr, config, p.mesDesde, p.mesHasta,
                    p.transformadores == null ? null : Arrays.asList(p.transformadores), idCorrida);
            // La validacion va despues de medir la duracion (EjecutorSecuencial ya la fijo): no cuenta en duracionMs,
            // igual que en el maestro. -1 = no hay archivo de referencia.
            r.parametros += ", toleranciaKwh " + toleranciaKwh;
            // Si la referencia esta mal formada no se pierde la analitica ya calculada: filasSinCuadrar = -1.
            try {
                r.filasSinCuadrar = ValidadorReferencia.contarSinCuadrar(carpetaDataset.resolve(ArchivosDataset.REFERENCIA),
                        Arrays.asList(r.porTransformador), p.mesDesde, p.mesHasta,
                        p.transformadores == null ? null : Arrays.asList(p.transformadores), toleranciaKwh);
            } catch (IOException | RuntimeException e) {
                r.filasSinCuadrar = -1;
                System.err.println("[monolito] no se pudo validar contra la referencia: " + e);
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException e) {
            throw new ErrorAmi("la analitica fallo: " + e.getMessage());
        }
        guardar(r, inicioMs);
        return r;
    }

    @Override
    public BalanceTransformador[] consultarBalance(Credencial c, String idCorrida, int mes, Current current)
            throws AccesoDenegado, ErrorAmi {
        control.exigir(c, Rol.Analista);
        return repositorio.consultarBalance(idCorrida, mes);
    }

    /** Carga el indice y las cuadrillas la primera vez (el llamador tiene el candado de "this"). */
    private void cargarDatos() throws IOException {
        if (indice == null) {
            indice = IndiceTelemetria.cargar(carpetaIndice, carpetaDataset.resolve(ArchivosDataset.TELEMETRIA));
        }
        if (cuadrillas == null) {
            Path archivo = carpetaDataset.resolve(ArchivosDataset.CUADRILLAS);
            cuadrillas = Files.exists(archivo) ? LectorCuadrillasCsv.leer(archivo) : null;
        }
    }

    /** Persiste el resultado; si falla la base, el analista igual recibe su resultado y el fallo queda en el log. */
    private void guardar(ResultadoAnalitica r, long inicioMs) {
        try {
            repositorio.guardarResultado(r, inicioMs);           // guarda el inicio real de la corrida
        } catch (ErrorAmi e) {
            System.err.println("[monolito] no se pudo guardar el resultado " + r.idCorrida + ": " + e.razon);
        }
    }
}
