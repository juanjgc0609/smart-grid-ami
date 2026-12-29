package ami.comun.analitica;

import SmartGrid.BalanceTransformador;
import SmartGrid.Segmento;
import SmartGrid.TareaBalance;
import ami.comun.dataset.LectorSegmento;
import ami.comun.dataset.ParserLinea;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Calcula el balance mensual de UN transformador: energia del macromedidor menos la suma de sus medidores.
 * Lo usan igual el monolito (en un for) y los trabajadores de la distribuida (Master-Worker).
 *
 * Redondeo (la referencia tiene 2 decimales): las energias mensuales de cada medidor se suman SIN redondear
 * y solo los totales se redondean a 2 decimales (inyectada y suma de medidores). Despues
 * perdidas = round2(inyectada ya redondeada - medidores ya redondeada) y
 * porcentaje = round2(perdidas / inyectada * 100). [PENDIENTE: verificar con la corrida real que la
 * referencia redondea asi.]
 * La clasificacion NO se pone aqui: la hace ClasificadorPerdidas despues.
 *
 * Cada llamada abre SU PROPIO FileChannel: si un hilo se interrumpe dentro de read, Java cierra el canal,
 * y asi solo se pierde la tarea de ese hilo. No se debe cancelar tareas con interrupcion.
 */
public final class CalculadorBalance {
    private final ConfigAnalitica config;

    public CalculadorBalance(ConfigAnalitica config) {
        this.config = config;
    }

    /** Redondeo a 2 decimales (mitad hacia arriba), usado en todo el calculo. */
    public static double redondear2(double valor) {
        return Math.round(valor * 100.0) / 100.0;
    }

    /**
     * Lee los segmentos de la tarea del archivo de telemetria (lo abre y lo cierra aqui) y devuelve un balance por cada mes
     * de mesDesde a mesHasta que tenga datos. Los meses anteriores a mesDesde que vengan en el segmento
     * (los incluye FabricaTareas) solo sirven de base para ULTIMA_MENOS_ULTIMA_MES_ANTERIOR.
     */
    public List<BalanceTransformador> procesar(TareaBalance tarea, Path telemetria) throws IOException {
        AcumuladorEnergia macro = new AcumuladorEnergia();
        boolean hayMacro = false;
        // un acumulador por dispositivo: sus segmentos (uno por mes) pueden venir separados en la tarea
        Map<String, AcumuladorEnergia> porMedidor = new LinkedHashMap<>();
        ParserLinea parser = new ParserLinea();      // un parser por llamada: este metodo es seguro entre hilos
        try (FileChannel canal = FileChannel.open(telemetria, StandardOpenOption.READ)) {
            for (Segmento s : tarea.segmentos) {
                boolean esMacro = s.deviceId.equals(tarea.macromedidorId);
                AcumuladorEnergia acumulador = esMacro ? macro
                        : porMedidor.computeIfAbsent(s.deviceId, k -> new AcumuladorEnergia());
                hayMacro |= esMacro;
                LectorSegmento lector = new LectorSegmento(canal, s.offsetInicio, s.offsetFin);
                boolean primera = true;
                while (lector.siguiente(parser)) {
                    if (primera) {
                        // Comprobacion barata: solo la primera fila de cada segmento (si el indice no corresponde al
                        // archivo, el segmento entero esta corrido y ya la primera fila lo delata; comparar cada fila
                        // crearia un String por fila en un bucle de millones).
                        if (!parser.meterId().equals(s.deviceId)) {
                            throw new IllegalStateException("El indice no corresponde al archivo: el segmento de "
                                    + s.deviceId + " [" + s.offsetInicio + ", " + s.offsetFin + ") empieza con una fila de "
                                    + parser.meterId() + ". Reconstruya el indice con construirIndice.");
                        }
                        primera = false;
                    }
                    acumulador.agregar(parser.mes(), parser.energiaAcumuladaKwh());
                }
            }
        }
        // el metodo viaja en la tarea (Separable Dependencies); si no lo trae (tarea armada a mano) se usa el de la config
        MetodoEnergia metodo;
        try {
            metodo = (tarea.metodoEnergia == null || tarea.metodoEnergia.isEmpty())
                    ? config.metodoEnergia : MetodoEnergia.valueOf(tarea.metodoEnergia);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("metodoEnergia invalido en tarea " + tarea.idTarea
                    + ": " + tarea.metodoEnergia, e);
        }
        List<AcumuladorEnergia> medidores = new ArrayList<>(porMedidor.values());
        if (!hayMacro) {
            throw new IllegalStateException("La tarea " + tarea.idTarea + " no trae el segmento del macromedidor "
                    + tarea.macromedidorId);
        }

        List<BalanceTransformador> resultado = new ArrayList<>();
        for (int mes = Math.max(1, tarea.mesDesde); mes <= Math.min(12, tarea.mesHasta); mes++) {
            int conDatos = 0;
            double sumaMedidores = 0.0;
            for (AcumuladorEnergia m : medidores) {
                if (m.lecturas(mes) > 0) {
                    conDatos++;
                    sumaMedidores += m.energiaDelMes(mes, metodo);     // sin redondear
                }
            }
            if (macro.lecturas(mes) == 0 && conDatos == 0) {
                continue;                              // mes sin ninguna lectura
            }
            BalanceTransformador b = new BalanceTransformador();
            b.transformerId = tarea.transformerId;
            b.circuitId = tarea.circuitId;
            b.mes = mes;
            b.energiaInyectadaKwh = redondear2(macro.energiaDelMes(mes, metodo));
            b.energiaMedidoresKwh = redondear2(sumaMedidores);
            b.perdidasKwh = redondear2(b.energiaInyectadaKwh - b.energiaMedidoresKwh);
            b.porcentajePerdidas = b.energiaInyectadaKwh > 0
                    ? redondear2(b.perdidasKwh / b.energiaInyectadaKwh * 100.0) : 0.0;
            b.clasificacion = "";
            b.medidoresConDatos = conDatos;
            b.medidoresEsperados = tarea.medidoresEsperados;      // viene de la topologia
            b.eventosCampo = 0;
            resultado.add(b);
        }
        return resultado;
    }
}
