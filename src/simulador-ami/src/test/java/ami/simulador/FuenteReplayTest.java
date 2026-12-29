package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import ami.comun.util.Tiempo;
import ami.simulador.fuente.FabricaFuentes;
import ami.simulador.fuente.FuenteDispositivo;
import ami.simulador.fuente.FuenteReplay;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** (a) FuenteReplay entrega todas las filas de un medidor, en orden de tiempo, cruzando el cambio de mes. */
class FuenteReplayTest {

    @BeforeAll
    static void requerirMuestra() {
        MuestraM1.requerir();
    }

    @Test
    void entregaTodasLasFilasDeUnMedidorEnOrdenCruzandoElMes() throws Exception {
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(MuestraM1.CARPETA));
        String transformador = mapa.transformadores().get(0);
        String medidor = mapa.medidoresDe(transformador).get(0);
        IndiceTelemetria indice = IndiceTelemetria.cargar(MuestraM1.INDICE, MuestraM1.CSV);
        long desde = Tiempo.epochMs("2025-01-31 00:00:00");
        long hasta = Tiempo.epochMs("2025-02-03 00:00:00");

        // lo esperado se lee directamente del CSV, sin pasar por el indice: las filas del medidor en orden de archivo
        List<Long> esperados = Files.readAllLines(MuestraM1.CSV).stream()
                .filter(l -> l.startsWith(medidor + ","))
                .map(l -> Tiempo.epochMs(l.split(",")[2]))
                .collect(Collectors.toList());
        assertTrue(esperados.size() > 2000, "la muestra deberia tener muchas filas del medidor");

        List<Long> obtenidos = new ArrayList<>();
        List<FuenteDispositivo> fuentes = FabricaFuentes.replay(mapa, transformador, indice, MuestraM1.CSV, desde, hasta);
        try {
            FuenteDispositivo fuente = fuentes.stream().filter(f -> f.dispositivoId().equals(medidor)).findFirst().get();
            Lectura l;
            while ((l = fuente.siguiente()) != null) {
                assertEquals(medidor, l.meterId);
                obtenidos.add(l.tsMedicion);
            }
        } finally {
            fuentes.forEach(FuenteDispositivo::close);
        }

        assertEquals(esperados, obtenidos, "mismas filas y en el mismo orden que en el CSV");
        for (int i = 1; i < obtenidos.size(); i++) {
            assertTrue(obtenidos.get(i) > obtenidos.get(i - 1), "el tiempo debe crecer estrictamente");
        }
        assertEquals(1, Tiempo.mes(obtenidos.get(0)));
        assertEquals(2, Tiempo.mes(obtenidos.get(obtenidos.size() - 1)), "debe haber cruzado a febrero");
    }

    @Test
    void respetaLaVentanaDesdeHasta() throws Exception {
        MapaTopologia mapa = new MapaTopologia(LectorTopologiaCsv.leer(MuestraM1.CARPETA));
        String transformador = mapa.transformadores().get(0);
        IndiceTelemetria indice = IndiceTelemetria.cargar(MuestraM1.INDICE, MuestraM1.CSV);
        long desde = Tiempo.epochMs("2025-01-31 12:00:00");
        long hasta = Tiempo.epochMs("2025-01-31 12:10:00");
        List<FuenteDispositivo> fuentes = FabricaFuentes.replay(mapa, transformador, indice, MuestraM1.CSV, desde, hasta);
        try {
            ((FuenteReplay) fuentes.get(0)).posicionar();
            ((FuenteReplay) fuentes.get(0)).posicionar(); // idempotente
            int n = 0;
            Lectura l;
            while ((l = fuentes.get(0).siguiente()) != null) {
                assertTrue(l.tsMedicion >= desde && l.tsMedicion < hasta);
                n++;
            }
            assertEquals(20, n, "10 minutos a una lectura cada 30 s");
        } finally {
            fuentes.forEach(FuenteDispositivo::close);
        }
    }
}
