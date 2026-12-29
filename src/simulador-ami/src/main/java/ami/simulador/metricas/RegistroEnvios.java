package ami.simulador.metricas;

import ami.simulador.canal.ResultadoEnvio;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Mide lo que el simulador envia: por cada segundo de reloj acumula lotes, datagramas enviados,
 * aceptados, rechazados (enviados - aceptados), perdidos seguros (descartados antes de salir) y sin confirmar y las latencias de
 * la llamada (una por lote, no por datagrama). Seguro entre hilos (un solo candado; el costo por lote es minimo).
 *
 * Definiciones: success rate = aceptados / enviados; missing rate = perdidos / enviados.
 * Los rechazados (el destino contesto que acepto menos) no son perdidos: son otra columna.
 */
public final class RegistroEnvios {
    /** Estadisticos de latencia en milisegundos. */
    public static final class Latencias {
        public final double min, media, p50, p95, p99, max;

        Latencias(List<Long> ns) {
            if (ns.isEmpty()) {
                min = media = p50 = p95 = p99 = max = Double.NaN;
                return;
            }
            long[] v = new long[ns.size()];
            double suma = 0;
            for (int i = 0; i < v.length; i++) {
                v[i] = ns.get(i);
                suma += v[i];
            }
            java.util.Arrays.sort(v);
            min = v[0] / 1e6;
            max = v[v.length - 1] / 1e6;
            media = suma / v.length / 1e6;
            p50 = percentil(v, 50);
            p95 = percentil(v, 95);
            p99 = percentil(v, 99);
        }

        /** Percentil por rango mas cercano: el valor en la posicion ceil(p/100 * n) de la lista ordenada. */
        private static double percentil(long[] ordenado, double p) {
            int pos = (int) Math.ceil(p / 100.0 * ordenado.length);
            return ordenado[Math.max(1, Math.min(pos, ordenado.length)) - 1] / 1e6;
        }
    }

    private static final class Segundo {
        long criticasReales, criticasInyectadas, criticasAceptadas, criticasSinConfirmar, criticasPerdidas, criticasAckParcial;
        long lotes, enviados, aceptados, rechazados, perdidos, sinConfirmar, criticas, ejecutados, atrasados, atrasoMaxMs;
        double planificados;
        final List<Long> latenciasNs = new ArrayList<>();
    }

    private final Object candado = new Object();
    private final TreeMap<Long, Segundo> porSegundo = new TreeMap<>();
    private final List<Long> todasLasLatencias = new ArrayList<>();
    private long lotes, enviados, aceptados, rechazados, perdidos, sinConfirmar, criticas;
    private long ticksAtrasados, criticosInyectados, emisores, emisoresError;
    private long criticasReales, criticasAceptadas, criticasSinConfirmar, criticasPerdidas, criticasAckParcial;
    private long criticasReintentos;   // solo ruta confiable: suma de (intentos - 1) de cada critica
    private long criticasInvalidas, criticasDescartadas;
    private boolean hayCriticasConfiables;
    private double nominalDps;
    private boolean cerrado;
    private long lecturasTerminal;      // lecturas R12 emitidas por Terminales Portatiles de Campo
    private final List<String> filasCriticas = new ArrayList<>();
    public long segundoActual() { synchronized (candado) { return Math.max(0, (System.nanoTime()-inicioNs)/1_000_000_000L); } }
    /** Cuenta una lectura emitida por un Terminal Portatil de Campo. */
    public void lecturaTerminal() { synchronized (candado) { if (!cerrado) lecturasTerminal++; } }
    public long lecturasTerminal() { synchronized (candado) { return lecturasTerminal; } }
    public void emisorCreado() { synchronized (candado) { if (!cerrado) emisores++; } }
    public void emisorTerminado(boolean error) { synchronized (candado) { if (!cerrado && error) emisoresError++; } }
    public long emisoresDetenidosPorError() { synchronized (candado) { return emisoresError; } }
    public long sinConfirmar() { synchronized (candado) { return sinConfirmar; } }
    public void nominal(double dps) { synchronized (candado) { if (!cerrado) nominalDps = dps; } }
    /** Expectativa nominal por dispositivo; puede contener fracciones de tick. */
    public void ticksPlanificados(long segundo, double cantidad) { synchronized (candado) {
        if (!cerrado) porSegundo.computeIfAbsent(segundo, k -> new Segundo()).planificados += cantidad;
    } }
    public boolean tickEjecutado(long previstoNs, long ahoraNs) { synchronized (candado) {
        if (cerrado) return false;
        Segundo s = porSegundo.computeIfAbsent(segundoActual(), k -> new Segundo());
        s.ejecutados++;
        long atraso = Math.max(0, (ahoraNs-previstoNs)/1_000_000L);
        if (atraso > 0) { s.atrasados++; ticksAtrasados++; }
        s.atrasoMaxMs = Math.max(s.atrasoMaxMs, atraso);
        return atraso > 0;
    } }
    /** Atraso adicional causado por una llamada mas larga que el periodo. */
    public void tickDemorado(long previstoNs, long ahoraNs, boolean contado) { synchronized (candado) {
        if (cerrado) return;
        Segundo s = porSegundo.computeIfAbsent(segundoActual(), k -> new Segundo());
        if (!contado) { s.atrasados++; ticksAtrasados++; }
        s.atrasoMaxMs = Math.max(s.atrasoMaxMs, Math.max(0, (ahoraNs-previstoNs)/1_000_000L));
    } }
    public void critica(long segundo, SmartGrid.Lectura l, String original, String origen, ResultadoEnvio r) {
        synchronized (candado) {
            if (cerrado) return;
            Segundo s = porSegundo.computeIfAbsent(segundo, k -> new Segundo());
            s.criticas++;
            criticas++;
            if (origen.equals("REAL")) { s.criticasReales++; criticasReales++; }
            else s.criticasInyectadas++;
            if (r.perdidoSeguro) { s.criticasPerdidas++; criticasPerdidas++; }
            else if (r.fallido) { s.criticasSinConfirmar++; criticasSinConfirmar++; }
            else if (r.aceptadas == r.enviadas) { s.criticasAceptadas++; criticasAceptadas++; }
            else { s.criticasAckParcial++; criticasAckParcial++; }
            String estado = r.fallido ? (r.perdidoSeguro ? "PERDIDO_SEGURO" : "SIN_CONFIRMAR")
                    : (r.aceptadas == r.enviadas ? "ACEPTADO" : "ACK_PARCIAL_SIN_DETALLE");
            filasCriticas.add(criticas + "," + l.meterId + "," + l.transformerId + "," + l.tsMedicion + ","
                    + l.tsEmision + "," + l.codigoEvento + "," + original + "," + origen + "," + estado + ","
                    + (r.latenciaNs < 0 ? "" : ms(r.latenciaNs/1e6)) + ",1");
        }
    }
    /**
     * Resultado FINAL de una critica enviada por la ruta confiable (destino distribuida): una sola fila por critica
     * en criticas_&lt;id&gt;.csv, escrita cuando el EmisorConfiable la confirma (CONFIRMADO) o al cerrar (SIN_CONFIRMAR).
     * La columna "seq" es el seq por medidor del idMensaje (idCorrida-meterId-seq). latenciaMs = acuse - tsEmision
     * (incluye el tiempo de corte y los reintentos); es negativa si no hubo acuse (SIN_CONFIRMAR: celda vacia).
     * Cuenta la critica en "criticas", y en criticas_aceptadas (CONFIRMADO) o criticas_sin_confirmar, y suma los
     * reintentos (intentos - 1) a criticas_reintentos. Las criticas del monolito siguen usando critica().
     */
    public void criticaConfiable(long segundo, SmartGrid.Lectura l, long seq, String original, String origen,
                                 boolean confirmada, int intentos, long latenciaMs) {
        synchronized (candado) {
            if (cerrado) return;
            Segundo s = porSegundo.computeIfAbsent(segundo, k -> new Segundo());
            hayCriticasConfiables = true;
            s.criticas++;
            criticas++;
            // una recargada llega como "RECARGADA_OUTBOX:<origen de la inyeccion>"
            String base = origen.substring(origen.lastIndexOf(':') + 1);
            if (base.equals("REAL")) { s.criticasReales++; criticasReales++; }
            else if (base.startsWith("INYECTADO")) s.criticasInyectadas++;
            if (confirmada) { s.criticasAceptadas++; criticasAceptadas++; }
            else { s.criticasSinConfirmar++; criticasSinConfirmar++; }
            criticasReintentos += Math.max(0, intentos - 1);
            filasCriticas.add(seq + "," + l.meterId + "," + l.transformerId + "," + l.tsMedicion + ","
                    + l.tsEmision + "," + l.codigoEvento + "," + original + "," + origen + ","
                    + (confirmada ? "CONFIRMADO" : "SIN_CONFIRMAR") + ","
                    + (confirmada && latenciaMs >= 0 ? Long.toString(latenciaMs) : "") + "," + intentos);
        }
    }

    /**
     * Critica con lectura invalida (no serializable): no se manda por la ruta confiable. Cuenta en "criticas" y en
     * criticas_invalidas, y deja una fila INVALIDA (seq 0: nunca se le asigno uno) sin latencia ni intentos.
     */
    public void criticaInvalida(long segundo, SmartGrid.Lectura l, String original, String origen) {
        synchronized (candado) {
            if (cerrado) return;
            hayCriticasConfiables = true;
            porSegundo.computeIfAbsent(segundo, k -> new Segundo()).criticas++;
            criticas++;
            criticasInvalidas++;
            if (l != null) {
                filasCriticas.add("0," + l.meterId + "," + l.transformerId + "," + l.tsMedicion + "," + l.tsEmision + ","
                        + l.codigoEvento + "," + original + "," + origen + ",INVALIDA,,0");
            }
        }
    }

    /** Critica que el EmisorConfiable no acepto porque ya estaba cerrado (no se envio ni se guardo). */
    public void criticaDescartada() {
        synchronized (candado) {
            if (cerrado) return;
            hayCriticasConfiables = true;
            criticasDescartadas++;
        }
    }

    public long criticasInvalidas() { synchronized (candado) { return criticasInvalidas; } }
    public long criticasDescartadas() { synchronized (candado) { return criticasDescartadas; } }
    public long criticasConfirmadas() { synchronized (candado) { return criticasAceptadas; } }
    public long criticasSinConfirmar() { synchronized (candado) { return criticasSinConfirmar; } }
    public long criticasReintentos() { synchronized (candado) { return criticasReintentos; } }

    /** Congela la duracion al decidir parar; permite completar llamadas que ya salieron. */
    public void detenerReloj() { synchronized (candado) { if (finNs < 0) finNs = System.nanoTime(); } }

    private long inicioNs = System.nanoTime();
    private long finNs = -1;

    /** Marca el comienzo de la corrida (el segundo 0 del CSV). */
    public void iniciar() { iniciar(System.nanoTime()); }

    public void iniciar(long origenNs) {
        synchronized (candado) {
            if (cerrado) return;
            inicioNs = origenNs;
            finNs = -1;
        }
    }

    public void terminar() {
        synchronized (candado) {
            detenerReloj();
            cerrado = true;
        }
    }

    /** Anota un lote en un segundo dado (para las pruebas con datos escritos a mano). */
    public void registrar(long segundo, ResultadoEnvio r) {
        synchronized (candado) {
            if (cerrado) return;
            Segundo s = porSegundo.computeIfAbsent(segundo, k -> new Segundo());
            s.lotes++;
            s.enviados += r.enviadas;
            lotes++;
            enviados += r.enviadas;
            if (r.fallido && !r.perdidoSeguro) {
                s.sinConfirmar += r.enviadas;
                sinConfirmar += r.enviadas;
            } else if (r.fallido) {
                s.perdidos += r.enviadas;
                perdidos += r.enviadas;
            } else {
                int rech = r.enviadas - r.aceptadas;
                s.aceptados += r.aceptadas;
                s.rechazados += rech;
                aceptados += r.aceptadas;
                rechazados += rech;
            }
            if (!r.fallido && r.latenciaNs >= 0) {
                s.latenciasNs.add(r.latenciaNs);
                todasLasLatencias.add(r.latenciaNs);
            }
        }
    }

    public void fijarCriticosInyectados(long n) {
        synchronized (candado) {
            if (!cerrado) criticosInyectados = n;
        }
    }

    public long lotes() { synchronized (candado) { return lotes; } }
    public long enviados() { synchronized (candado) { return enviados; } }
    public long aceptados() { synchronized (candado) { return aceptados; } }
    public long rechazados() { synchronized (candado) { return rechazados; } }
    public long perdidos() { synchronized (candado) { return perdidos; } }
    public long ticksAtrasados() { synchronized (candado) { return ticksAtrasados; } }
    public long criticosInyectados() { synchronized (candado) { return criticosInyectados; } }

    /** Aceptados / enviados (0 si no se envio nada). */
    public double successRate() {
        synchronized (candado) {
            return enviados == 0 ? 0 : (double) aceptados / enviados;
        }
    }

    /** Perdidos / enviados (0 si no se envio nada). */
    public double missingRate() {
        synchronized (candado) {
            return enviados == 0 ? 0 : (double) perdidos / enviados;
        }
    }

    /** Duracion en segundos desde iniciar() hasta terminar() (o hasta ahora si aun no termino). */
    public double duracionSeg() {
        synchronized (candado) {
            long fin = finNs >= 0 ? finNs : System.nanoTime();
            return (fin - inicioNs) / 1e9;
        }
    }

    public double throughputMedio() {
        double d = duracionSeg();
        return d <= 0 ? 0 : aceptados() / d;
    }

    public Latencias latencias() {
        synchronized (candado) {
            return new Latencias(new ArrayList<>(todasLasLatencias));
        }
    }

    /** Resumen para imprimir al final de la corrida. */
    public String texto() {
        synchronized (candado) {
            Latencias l = latencias();
            String texto = String.format(Locale.ROOT,
                    "Duracion: %.1f s | lotes: %d%n"
                    + "Datagramas enviados: %d | aceptados: %d | rechazados: %d | perdidos: %d%n"
                    + "Throughput medio: %.1f datagramas/s | success rate: %.4f | missing rate: %.4f%n"
                    + "Latencia de la llamada por lote (ms): min %s | media %s | p50 %s | p95 %s | p99 %s | max %s%n"
                    + "Ticks atrasados: %d | criticos inyectados: %d | sin confirmar: %d | emisores: %d | detenidos por error: %d | lecturas terminal: %d",
                    duracionSeg(), lotes(), enviados(), aceptados(), rechazados(), perdidos(), throughputMedio(),
                    successRate(), missingRate(), ms(l.min), ms(l.media), ms(l.p50), ms(l.p95), ms(l.p99), ms(l.max),
                    ticksAtrasados(), criticosInyectados(), sinConfirmar(), emisores, emisoresError, lecturasTerminal);
            if (hayCriticasConfiables) {
                texto += String.format(Locale.ROOT,
                        "%nCriticas (ruta confiable): emitidas %d | confirmadas %d | sin confirmar %d | reintentos %d"
                        + " | invalidas %d | descartadas al cerrar %d",
                        criticas, criticasAceptadas, criticasSinConfirmar, criticasReintentos,
                        criticasInvalidas, criticasDescartadas);
            }
            return texto;
        }
    }

    // ---- CSV ----

    public static final String CABECERA_ENVIOS =
            "segundo,lotes,enviados,aceptados,rechazados,perdidos,lat_min_ms,lat_media_ms,lat_p50_ms,lat_p95_ms,lat_p99_ms,lat_max_ms,sin_confirmar,criticas,ticks_planificados,ticks_ejecutados,ticks_atrasados,atraso_max_ms,criticas_reales,criticas_inyectadas,criticas_aceptadas,criticas_sin_confirmar,criticas_perdidas_seguras,criticas_ack_parcial";
    public static final String CABECERA_RESUMEN =
            "id_corrida,destino,modo,duracion_s,lotes,enviados,aceptados,rechazados,perdidos,criticos_inyectados,"
            + "throughput_medio_dps,success_rate,missing_rate,lat_min_ms,lat_media_ms,lat_p50_ms,lat_p95_ms,lat_p99_ms,"
            + "lat_max_ms,ticks_atrasados,sin_confirmar,criticas,emisores,emisores_detenidos_por_error,carga_nominal_dps,carga_ofrecida_dps,criticas_reales,criticas_aceptadas,criticas_sin_confirmar,criticas_perdidas_seguras,criticas_ack_parcial,criticas_reintentos,criticas_invalidas,criticas_descartadas,lecturas_terminal";

    /** Escribe envios_&lt;idCorrida&gt;.csv y resumen_&lt;idCorrida&gt;.csv en la carpeta; devuelve las dos rutas. */
    public List<Path> escribir(Path carpeta, String idCorrida, String destino, String modo) throws IOException {
        Files.createDirectories(carpeta);
        Path envios = carpeta.resolve("envios_" + idCorrida + ".csv");
        Path resumen = carpeta.resolve("resumen_" + idCorrida + ".csv");
        escribirEnvios(envios);
        escribirResumen(resumen, idCorrida, destino, modo);
        Path criticasCsv = carpeta.resolve("criticas_" + idCorrida + ".csv");
        List<String> filas = new ArrayList<>();
        filas.add("seq,meterId,transformerId,tsMedicion,tsEmision,codigo,codigo_original,origen,resultado,latencia_ms,intentos");
        synchronized (candado) { filas.addAll(filasCriticas); }
        Files.write(criticasCsv, filas, StandardCharsets.UTF_8);
        return List.of(envios, resumen, criticasCsv);
    }

    /** Una fila por segundo de reloj, de 0 al ultimo con datos; los segundos sin envios llevan ceros y latencias vacias. */
    private void escribirEnvios(Path archivo) throws IOException {
        Map<Long, Segundo> copia;
        synchronized (candado) {
            copia = new TreeMap<>();
            for (Map.Entry<Long, Segundo> e : porSegundo.entrySet()) {
                Segundo s = new Segundo();
                s.lotes = e.getValue().lotes;
                s.enviados = e.getValue().enviados;
                s.aceptados = e.getValue().aceptados;
                s.rechazados = e.getValue().rechazados;
                s.perdidos = e.getValue().perdidos;
                s.sinConfirmar = e.getValue().sinConfirmar;
                s.criticas = e.getValue().criticas;
                s.planificados = e.getValue().planificados;
                s.ejecutados = e.getValue().ejecutados;
                s.atrasados = e.getValue().atrasados;
                s.atrasoMaxMs = e.getValue().atrasoMaxMs;
                s.criticasReales = e.getValue().criticasReales;
                s.criticasInyectadas = e.getValue().criticasInyectadas;
                s.criticasAceptadas = e.getValue().criticasAceptadas;
                s.criticasSinConfirmar = e.getValue().criticasSinConfirmar;
                s.criticasPerdidas = e.getValue().criticasPerdidas;
                s.criticasAckParcial = e.getValue().criticasAckParcial;
                s.latenciasNs.addAll(e.getValue().latenciasNs);
                copia.put(e.getKey(), s);
            }
        }
        try (BufferedWriter w = Files.newBufferedWriter(archivo, StandardCharsets.UTF_8)) {
            w.write(CABECERA_ENVIOS);
            w.newLine();
            long ultimo = copia.isEmpty() ? -1 : ((TreeMap<Long, Segundo>) copia).lastKey();
            for (long seg = 0; seg <= ultimo; seg++) {
                Segundo s = copia.get(seg);
                if (s == null) {
                    w.write(seg + ",0,0,0,0,0,,,,,,,0,0,0,0,0,0,0,0,0,0,0,0");
                } else {
                    Latencias l = new Latencias(s.latenciasNs);
                    w.write(seg + "," + s.lotes + "," + s.enviados + "," + s.aceptados + "," + s.rechazados + ","
                            + s.perdidos + "," + ms(l.min) + "," + ms(l.media) + "," + ms(l.p50) + "," + ms(l.p95)
                            + "," + ms(l.p99) + "," + ms(l.max) + "," + s.sinConfirmar + "," + s.criticas
                            + "," + s.planificados + "," + s.ejecutados + "," + s.atrasados + "," + s.atrasoMaxMs
                            + "," + s.criticasReales + "," + s.criticasInyectadas + "," + s.criticasAceptadas
                            + "," + s.criticasSinConfirmar + "," + s.criticasPerdidas + "," + s.criticasAckParcial);
                }
                w.newLine();
            }
        }
    }

    private void escribirResumen(Path archivo, String idCorrida, String destino, String modo) throws IOException {
        synchronized (candado) {
            Latencias l = latencias();
            try (BufferedWriter w = Files.newBufferedWriter(archivo, StandardCharsets.UTF_8)) {
                w.write(CABECERA_RESUMEN);
                w.newLine();
                w.write(String.format(Locale.ROOT, "%s,%s,%s,%.3f,%d,%d,%d,%d,%d,%d,%.3f,%.6f,%.6f,%s,%s,%s,%s,%s,%s,%d",
                        idCorrida, destino, modo, duracionSeg(), lotes(), enviados(), aceptados(), rechazados(),
                        perdidos(), criticosInyectados(), throughputMedio(), successRate(), missingRate(),
                        ms(l.min), ms(l.media), ms(l.p50), ms(l.p95), ms(l.p99), ms(l.max), ticksAtrasados())
                        + String.format(Locale.ROOT, ",%d,%d,%d,%d,%.3f,%.3f", sinConfirmar, criticas, emisores, emisoresError,
                                nominalDps, duracionSeg() <= 0 ? 0 : enviados()/duracionSeg())
                        + "," + criticasReales + "," + criticasAceptadas + "," + criticasSinConfirmar + "," + criticasPerdidas + "," + criticasAckParcial + "," + criticasReintentos
                        + "," + criticasInvalidas + "," + criticasDescartadas + "," + lecturasTerminal);
                w.newLine();
            }
        }
    }

    /** Milisegundos con 3 decimales; vacio si no hay dato (NaN). */
    private static String ms(double valor) {
        return Double.isNaN(valor) ? "" : String.format(Locale.ROOT, "%.3f", valor);
    }
}
