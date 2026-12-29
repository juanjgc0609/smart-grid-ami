package ami.simulador.canal;

import SmartGrid.ErrorAmi;
import SmartGrid.GestorReportesCampoPrx;
import SmartGrid.IngestaPrx;
import SmartGrid.Lectura;
import SmartGrid.ReceptorConfiablePrx;
import SmartGrid.RegistroServiciosPrx;
import SmartGrid.ReporteCampo;
import SmartGrid.SenalCritica;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Canal hacia la arquitectura distribuida. Ninguna instancia tiene direccion fija: se piden al Registro
 * (Broker: RegistroServicios.localizar("Ingesta") y localizar("ReceptorConfiable"), por turnos entre instancias)
 * y si una llamada falla se vuelve a localizar para la siguiente.
 *   - Lecturas normales: enviar() -> Ingesta.recibirLote, sin reintentos (la llamada la hace un CanalDirecto).
 *   - Senales criticas: entregarConfiable() -> ReceptorConfiable.entregar (Reliable Messaging). Una sola llamada,
 *     sin reintentos aqui: el reintento es del EmisorConfiable, que envuelve a CanalConFallos, para que cada
 *     reintento cruce de nuevo el enlace con fallos.
 *   - Reportes de la cuadrilla (R1.3): registrarReporte() -> GestorReportesCampo, localizado en el registro en cada
 *     reporte (son pocos y los escribe una persona).
 * enviarCriticos() NO se redefine: el destino distribuida no lo usa (las criticas van por entregarConfiable).
 */
public final class CanalDistribuido implements CanalEnvio {
    private static final int ERRORES_A_IMPRIMIR = 3;

    private final RegistroServiciosPrx registro;
    private final CanalDirecto directo;
    private final String idCorrida;
    private final long intervaloNs;
    private long ultimaLocalizacionNs;
    private volatile boolean relocalizar;

    // Proxy del receptor confiable: se localiza la primera vez que se necesita (null hasta entonces).
    private volatile ReceptorConfiablePrx receptor;
    private long ultimaLocalizacionReceptorNs;
    private volatile boolean relocalizarReceptor = true;
    private final AtomicLong erroresReceptor = new AtomicLong();
    private final AtomicLong erroresLocalizar = new AtomicLong();

    public CanalDistribuido(RegistroServiciosPrx registro, String idCorrida) throws ErrorAmi {
        this(registro, idCorrida, 10);
    }

    public CanalDistribuido(RegistroServiciosPrx registro, String idCorrida, double segundos) throws ErrorAmi {
        this.registro = registro;
        this.idCorrida = idCorrida;
        intervaloNs = (long) (segundos * 1e9);
        this.directo = new CanalDirecto(localizar(), idCorrida);
        ultimaLocalizacionNs = System.nanoTime();
    }

    private IngestaPrx localizar() throws ErrorAmi {
        return IngestaPrx.uncheckedCast(registro.localizar("Ingesta"));
    }

    @Override
    public ResultadoEnvio enviar(Lectura[] lote) {
        actualizar();
        ResultadoEnvio r = directo.enviar(lote);
        if (r.fallido) relocalizar = true; // no reenvia: la entrega pudo ocurrir
        return r;
    }

    private void actualizar() {
        synchronized (this) {
            long ahora = System.nanoTime();
            if (!relocalizar && ahora - ultimaLocalizacionNs < intervaloNs) return;
            ultimaLocalizacionNs = ahora; // tambien limita consultas si el registro esta caido
            relocalizar = false;
        }
        try { directo.cambiarProxy(localizar()); }
        catch (Exception e) { System.err.println("[canal] no se pudo relocalizar: " + e); }
    }

    /** Reliable Messaging: una llamada ReceptorConfiable.entregar; cualquier excepcion = fallo sin confirmados. */
    @Override
    public ResultadoConfiable entregarConfiable(SenalCritica[] senales, int intento) {
        ReceptorConfiablePrx prx = receptorActual();
        if (prx == null) return ResultadoConfiable.fallido();
        try {
            return ResultadoConfiable.confirmados(prx.entregar(idCorrida, senales));
        } catch (Exception e) {                        // ErrorAmi o excepcion local de Ice
            relocalizarReceptor = true;
            long n = erroresReceptor.incrementAndGet();
            if (n <= ERRORES_A_IMPRIMIR) System.err.println("[canal] entregar fallo (" + n + "): " + e);
            return ResultadoConfiable.fallido();
        }
    }

    /** Devuelve el proxy del receptor, localizandolo de nuevo si toca. No sostiene el candado durante la llamada al registro. */
    private ReceptorConfiablePrx receptorActual() {
        boolean localizarAhora;
        synchronized (this) {
            long ahora = System.nanoTime();
            localizarAhora = receptor == null || relocalizarReceptor || ahora - ultimaLocalizacionReceptorNs >= intervaloNs;
            if (localizarAhora) {
                ultimaLocalizacionReceptorNs = ahora;
                relocalizarReceptor = false;
            }
        }
        if (localizarAhora) {
            try { receptor = ReceptorConfiablePrx.uncheckedCast(registro.localizar("ReceptorConfiable")); }
            catch (Exception e) {
                long n = erroresLocalizar.incrementAndGet();
                if (n <= ERRORES_A_IMPRIMIR) System.err.println("[canal] no se pudo localizar ReceptorConfiable (" + n + "): " + e);
            }
        }
        return receptor;
    }

    @Override
    public boolean registrarReporte(ReporteCampo reporte) {
        try {
            return CanalDirecto.registrarEn(GestorReportesCampoPrx.uncheckedCast(registro.localizar("GestorReportesCampo")), reporte);
        } catch (Exception e) {                        // ServicioNoDisponible o excepcion local de Ice
            System.err.println("[canal] no se pudo localizar GestorReportesCampo: " + e);
            return false;
        }
    }

    @Override
    public void cerrar() {
        directo.cerrar();
    }
}
