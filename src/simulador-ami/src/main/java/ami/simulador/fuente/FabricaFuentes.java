package ami.simulador.fuente;

import SmartGrid.Segmento;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import ami.comun.util.Tiempo;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Arma las fuentes de un transformador: sus medidores y, al final, su macromedidor
 * (el orden importa para la fuente sintetica).
 */
public final class FabricaFuentes {
    /** Perdida del macromedidor sintetico: 3,5 % (cerca de la perdida tecnica normal del dataset). */
    public static final double PERDIDA_SINTETICA = 0.035;

    private FabricaFuentes() { }

    /** Replay: un canal de archivo para todo el transformador (lo usa solo su emisor). */
    public static List<FuenteDispositivo> replay(MapaTopologia mapa, String transformerId, IndiceTelemetria indice,
                                                 Path csv, long desdeMs, long hastaMs) throws IOException {
        int mesDesde = Tiempo.mes(desdeMs);
        int mesHasta = Tiempo.mes(hastaMs - 1);
        FileChannel canal = FileChannel.open(csv, StandardOpenOption.READ);
        List<FuenteDispositivo> lista = new ArrayList<>();
        List<String> ids = new ArrayList<>(mapa.medidoresDe(transformerId));
        ids.add(mapa.macroDe(transformerId));
        try {
            for (String id : ids) {
                // un segmento por mes (en el archivo real los meses de un dispositivo no son contiguos)
                List<Segmento> segmentos = indice.segmentos(id, mesDesde, mesHasta);
                lista.add(new FuenteReplay(id, canal, segmentos, desdeMs, hastaMs));
            }
            return lista;
        } catch (RuntimeException | Error e) { canal.close(); throw e; }
    }

    /** Sintetica: lecturas inventadas a partir de la topologia. */
    public static List<FuenteDispositivo> sintetica(MapaTopologia mapa, String transformerId, long desdeMs,
                                                    long hastaMs, long semilla) {
        List<FuenteDispositivo> lista = new ArrayList<>();
        List<FuenteSintetica> medidores = new ArrayList<>();
        for (String id : mapa.medidoresDe(transformerId)) {
            FuenteSintetica f = new FuenteSintetica(id, transformerId, desdeMs, hastaMs, semilla);
            medidores.add(f);
            lista.add(f);
        }
        lista.add(FuenteSintetica.macro(mapa.macroDe(transformerId), transformerId, desdeMs, hastaMs, semilla,
                medidores, PERDIDA_SINTETICA));
        return lista;
    }
}
