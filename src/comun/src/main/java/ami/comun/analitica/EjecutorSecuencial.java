package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.TareaBalance;
import ami.comun.csv.LectorCuadrillasCsv;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Analitica de un solo hilo: construye las tareas y las procesa una tras otra en un for.
 * Es la base del monolito y la referencia con la que se compara la version distribuida.
 */
public final class EjecutorSecuencial {
    private EjecutorSecuencial() { }

    /** Version comoda: lee topologia y cuadrillas (si existe el archivo) de la carpeta del dataset. */
    public static ResultadoAnalitica ejecutar(Path carpetaDataset, IndiceTelemetria indice, ConfigAnalitica config,
                                              int mesDesde, int mesHasta, Collection<String> transformadores,
                                              String idCorrida) throws IOException {
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(carpetaDataset));
        Path archivoCuadrillas = carpetaDataset.resolve(ArchivosDataset.CUADRILLAS);
        List<ReporteCampo> cuadrillas = Files.exists(archivoCuadrillas)
                ? LectorCuadrillasCsv.leer(archivoCuadrillas) : null;
        return ejecutar(carpetaDataset.resolve(ArchivosDataset.TELEMETRIA), mapa, indice, cuadrillas, config,
                mesDesde, mesHasta, transformadores, idCorrida);
    }

    public static ResultadoAnalitica ejecutar(Path telemetria, MapaTopologia mapa, IndiceTelemetria indice,
                                              List<ReporteCampo> cuadrillas, ConfigAnalitica config,
                                              int mesDesde, int mesHasta, Collection<String> transformadores,
                                              String idCorrida) throws IOException {
        MedidorRecursos recursos = new MedidorRecursos();
        long inicio = System.nanoTime();
        List<TareaBalance> tareas = FabricaTareas.crear(mapa, indice, config, mesDesde, mesHasta, transformadores);
        CalculadorBalance calculador = new CalculadorBalance(config);
        List<BalanceTransformador> balances = new ArrayList<>();
        for (TareaBalance tarea : tareas) {                      // un solo hilo, una tarea tras otra
            balances.addAll(calculador.procesar(tarea, telemetria));
        }
        long ms = (System.nanoTime() - inicio) / 1_000_000L;
        ResultadoAnalitica r = ArmadorResultado.armar(idCorrida, "secuencial", 1, ms, balances, cuadrillas, mapa, config);
        r.cpuMsTotal = recursos.cpuMs();
        r.memPicoMb = recursos.memPicoMb();
        r.cargaMaquina = MedidorRecursos.cargaMaquina();
        r.tareasReasignadas = 0;                 // no hay reasignacion en la version secuencial
        r.filasSinCuadrar = 0;                   // lo rellena quien valida contra la referencia
        r.parametros = "meses " + mesDesde + "-" + mesHasta + ", transformadores "
                + (transformadores == null || transformadores.isEmpty() ? "todos" : transformadores.size())
                + ", metodoEnergia " + config.metodoEnergia;
        return r;
    }
}
