package ami.simulador.canal;

import SmartGrid.Lectura;
import SmartGrid.ReporteCampo;
import SmartGrid.SenalCritica;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleSupplier;

/**
 * Inyeccion de fallos de red: decorador de cualquier CanalEnvio.
 *   corte:     durante la ventana [corteInicioSeg, corteInicioSeg + corteSeg) TODO se descarta.
 *   perdida:   con probabilidad p el lote se descarta antes de enviarse.
 *   perderAck: con probabilidad p el lote SI llega, pero al llamador se le informa fallo (se perdio la confirmacion).
 * El reloj inyectado comparte el origen de la corrida. Los metodos sin numero de intento usan el intento 1 (no
 * reintentan). Quien reintenta (el EmisorConfiable) pasa el numero de intento: cada intento sortea de nuevo.
 * En la ruta confiable (entregarConfiable) estos tres fallos se aplican por senal.
 */
public final class CanalConFallos implements CanalEnvio {
    private final CanalEnvio destino;
    private final double corteInicioSeg;
    private final double corteSeg;
    private final double perdida;
    private final double perderAck;
    private final DoubleSupplier relojSeg;
    private final long semilla;

    public CanalConFallos(CanalEnvio destino, double corteInicioSeg, double corteSeg, double perdida,
                          double perderAck, long semilla) {
        this(destino, corteInicioSeg, corteSeg, perdida, perderAck, semilla, relojDesdeAhora());
    }

    /** relojSeg devuelve los segundos transcurridos desde el inicio de la corrida. */
    public CanalConFallos(CanalEnvio destino, double corteInicioSeg, double corteSeg, double perdida,
                          double perderAck, long semilla, DoubleSupplier relojSeg) {
        this.destino = destino;
        this.corteInicioSeg = corteInicioSeg;
        this.corteSeg = corteSeg;
        this.perdida = perdida;
        this.perderAck = perderAck;
        this.relojSeg = relojSeg;
        this.semilla = semilla;
    }

    private static DoubleSupplier relojDesdeAhora() {
        long inicio = System.nanoTime();
        return () -> (System.nanoTime() - inicio) / 1e9;
    }

    @Override
    public ResultadoEnvio enviar(Lectura[] lote) {
        return pasar(lote, false, 1);
    }

    @Override
    public ResultadoEnvio enviarCriticos(Lectura[] lote) {
        return pasar(lote, true, 1);
    }

    @Override public ResultadoEnvio enviar(Lectura[] lote, int intento) { return pasar(lote, false, intento); }
    @Override public ResultadoEnvio enviarCriticos(Lectura[] lote, int intento) { return pasar(lote, true, intento); }

    private ResultadoEnvio pasar(Lectura[] lote, boolean criticos, int intento) {
        if (intento < 1) throw new IllegalArgumentException("intento debe ser >= 1");
        double ahora = relojSeg.getAsDouble();
        if (corteSeg > 0 && ahora >= corteInicioSeg && ahora < corteInicioSeg + corteSeg) {
            return ResultadoEnvio.fallo(lote.length, -1);           // el enlace esta caido: no hay llamada
        }
        if (sorteo(perdida, lote, intento, 0)) {
            return ResultadoEnvio.fallo(lote.length, -1);           // se pierde antes de salir
        }
        ResultadoEnvio r = criticos ? destino.enviarCriticos(lote) : destino.enviar(lote);
        if (!r.fallido && sorteo(perderAck, lote, intento, 1)) {
            return ResultadoEnvio.fallo(lote.length, r.latenciaNs); // llego, pero el emisor no se entera
        }
        return r;
    }

    /**
     * Ruta confiable: los fallos se deciden POR SENAL, con la semilla, el idMensaje y el intento (sin estado
     * compartido, igual que sorteo). Un reintento tiene otro numero de intento y por tanto otro sorteo.
     *   corte:     nada llega y no hay llamada (fallo).
     *   perdida:   esa senal no se manda.
     *   perderAck: la senal SI llego al receptor, pero su id se quita de los confirmados.
     */
    @Override
    public ResultadoConfiable entregarConfiable(SenalCritica[] senales, int intento) {
        if (intento < 1) throw new IllegalArgumentException("intento debe ser >= 1");
        double ahora = relojSeg.getAsDouble();
        if (corteSeg > 0 && ahora >= corteInicioSeg && ahora < corteInicioSeg + corteSeg) {
            return ResultadoConfiable.fallido();
        }
        List<SenalCritica> salen = new ArrayList<>();
        for (SenalCritica s : senales) {
            if (!sorteoId(perdida, s.idMensaje, intento, 0)) salen.add(s);
        }
        if (salen.isEmpty()) {
            // todas se perdieron por Fallos.Perdida: sin confirmados pero NO es fallo del canal (el emisor sigue
            // con la siguiente tanda); solo el corte de enlace devuelve fallido()
            return ResultadoConfiable.confirmados(new String[0]);
        }
        ResultadoConfiable r = destino.entregarConfiable(salen.toArray(new SenalCritica[0]), intento);
        if (r.fallo) return r;
        List<String> acuses = new ArrayList<>();
        for (String id : r.idsConfirmados) {
            if (!sorteoId(perderAck, id, intento, 1)) acuses.add(id);
        }
        return ResultadoConfiable.confirmados(acuses.toArray(new String[0]));
    }

    private boolean sorteoId(double probabilidad, String idMensaje, int intento, int tipo) {
        long h = semilla ^ ((long) intento << 32) ^ tipo;
        h = mezclar(h ^ idMensaje.hashCode());
        return (mezclar(h) >>> 11) * 0x1.0p-53 < probabilidad;
    }

    // Sin estado compartido: el orden de los hilos y el destino no cambian la perdida.
    private boolean sorteo(double probabilidad, Lectura[] lote, int intento, int tipo) {
        long h = semilla ^ ((long) intento << 32) ^ tipo;
        for (Lectura l : lote) {
            if (l != null) { h = mezclar(h ^ l.meterId.hashCode()); h = mezclar(h ^ l.tsMedicion); }
        }
        return (mezclar(h) >>> 11) * 0x1.0p-53 < probabilidad;
    }

    private static long mezclar(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }

    /** Los fallos inyectados son del flujo de datagramas; el reporte de la cuadrilla pasa directo al destino. */
    @Override
    public boolean registrarReporte(ReporteCampo reporte) {
        return destino.registrarReporte(reporte);
    }

    @Override
    public void cerrar() {
        destino.cerrar();
    }
}
