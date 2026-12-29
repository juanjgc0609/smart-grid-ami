package ami.comun.analitica;

import SmartGrid.Segmento;
import SmartGrid.TareaBalance;
import ami.comun.dataset.IndiceTelemetria;
import ami.comun.dominio.MapaTopologia;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Master-Worker: parte el trabajo en tareas independientes. Una tarea = un transformador con todos
 * los meses pedidos y los segmentos de bytes de sus dispositivos (macro + medidores): un segmento por
 * (dispositivo, mes), ordenados por offset para leer el disco de forma secuencial.
 * Los segmentos hacen la tarea autocontenida: quien la reciba solo necesita el archivo de telemetria.
 */
public final class FabricaTareas {
    private FabricaTareas() { }

    /**
     * @param transformadores ids a procesar; null o vacia = todos los de la topologia
     * @throws IllegalArgumentException si los meses no cumplen 1 &lt;= mesDesde &lt;= mesHasta &lt;= 12 o hay un
     *         transformador desconocido
     * @throws IllegalStateException si un transformador no tiene NINGUNA lectura de su macromedidor en los meses
     *         pedidos mesDesde..mesHasta (el mes anterior que se agrega para ULTIMA_MENOS_ULTIMA_MES_ANTERIOR no
     *         cuenta para esta validacion) (no se puede calcular su balance y no se omite en silencio). Un medidor sin lecturas SI es posible
     *         (medidor danado o sin reporte): no es error, se ve como medidoresConDatos &lt; medidoresEsperados.
     */
    public static List<TareaBalance> crear(MapaTopologia mapa, IndiceTelemetria indice, ConfigAnalitica config,
                                           int mesDesde, int mesHasta, Collection<String> transformadores) {
        if (mesDesde < 1 || mesHasta > 12 || mesDesde > mesHasta) {
            throw new IllegalArgumentException("Rango de meses invalido: " + mesDesde + " a " + mesHasta
                    + " (se exige 1 <= mesDesde <= mesHasta <= 12)");
        }
        List<String> ids = (transformadores == null || transformadores.isEmpty())
                ? mapa.transformadores() : new ArrayList<>(transformadores);
        // este metodo necesita el ultimo valor del mes anterior: se amplia el segmento un mes hacia atras
        int mesInicioSegmento = (config.metodoEnergia == MetodoEnergia.ULTIMA_MENOS_ULTIMA_MES_ANTERIOR)
                ? Math.max(1, mesDesde - 1) : mesDesde;

        List<TareaBalance> tareas = new ArrayList<>();
        for (String t : ids) {
            String macro = mapa.macroDe(t);
            if (macro == null) {
                throw new IllegalArgumentException("Transformador desconocido: " + t);
            }
            // el macromedidor debe tener datos en los meses PEDIDOS (el mes extra de atras no cuenta: con datos solo
            // en mesDesde-1 el balance saldria vacio en silencio)
            if (indice.segmentos(macro, mesDesde, mesHasta).isEmpty()) {
                throw new IllegalStateException("El transformador " + t + " no tiene lecturas de su macromedidor "
                        + macro + " en los meses " + mesDesde + " a " + mesHasta
                        + " del indice: no se puede calcular su balance");
            }
            // un segmento por (dispositivo, mes): en el archivo real los meses de un dispositivo NO son contiguos
            List<Segmento> segmentos = new ArrayList<>(indice.segmentos(macro, mesInicioSegmento, mesHasta));
            for (String medidor : mapa.medidoresDe(t)) {
                segmentos.addAll(indice.segmentos(medidor, mesInicioSegmento, mesHasta));
            }
            // en orden de posicion en el archivo: la lectura del disco avanza siempre hacia adelante
            segmentos.sort(Comparator.comparingLong(s -> s.offsetInicio));
            TareaBalance tarea = new TareaBalance();
            tarea.idTarea = "balance-" + t + "-" + mesDesde + "-" + mesHasta;
            tarea.transformerId = t;
            tarea.circuitId = mapa.circuitoDe(t);
            tarea.macromedidorId = macro;
            tarea.mesDesde = mesDesde;
            tarea.mesHasta = mesHasta;
            tarea.medidoresEsperados = mapa.medidoresDe(t).size();     // de la topologia, no de los segmentos hallados
            tarea.segmentos = segmentos.toArray(new Segmento[0]);
            tarea.metodoEnergia = config.metodoEnergia.name();       // Separable Dependencies: la tarea lleva su metodo
            tareas.add(tarea);
        }
        return tareas;
    }

    /**
     * Master-Worker con tareas mas pequenas: parte mesDesde..mesHasta en bloques de mesesPorTarea meses y llama a
     * crear() por cada bloque. Con mesesPorTarea=1 y el ano completo salen 12 tareas por transformador (960 en
     * total); con mesesPorTarea=12 salen las mismas tareas que crear(1, 12). Las tareas quedan ordenadas por
     * bloque y, dentro de cada bloque, por transformador. Se valida el rango completo; un bloque
     * sin lecturas del macromedidor se omite sin abortar los otros meses.
     *
     * @throws IllegalArgumentException si mesesPorTarea &lt; 1 o los meses no son validos
     */
    public static List<TareaBalance> crearPorBloques(MapaTopologia mapa, IndiceTelemetria indice, ConfigAnalitica config,
                                                     int mesDesde, int mesHasta, Collection<String> transformadores,
                                                     int mesesPorTarea) {
        if (mesesPorTarea < 1) {
            throw new IllegalArgumentException("mesesPorTarea debe ser >= 1, no " + mesesPorTarea);
        }
        if (mesDesde < 1 || mesHasta > 12 || mesDesde > mesHasta) {
            throw new IllegalArgumentException("Rango de meses invalido: " + mesDesde + " a " + mesHasta
                    + " (se exige 1 <= mesDesde <= mesHasta <= 12)");
        }
        List<TareaBalance> completas = crear(mapa, indice, config, mesDesde, mesHasta, transformadores);
        List<TareaBalance> tareas = new ArrayList<>();
        for (int desde = mesDesde; desde <= mesHasta; desde = (int) Math.min(13L, (long) desde + mesesPorTarea)) {
            int hasta = Math.min(mesHasta, (int) Math.min(12L, (long) desde + mesesPorTarea - 1));
            for (TareaBalance completa : completas) {
                if (!indice.segmentos(completa.macromedidorId, desde, hasta).isEmpty()) {
                    tareas.addAll(crear(mapa, indice, config, desde, hasta, List.of(completa.transformerId)));
                }
            }
        }
        return tareas;
    }
}
