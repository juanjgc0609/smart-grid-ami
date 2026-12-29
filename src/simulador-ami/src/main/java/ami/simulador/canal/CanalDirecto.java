package ami.simulador.canal;

import SmartGrid.GestorReportesCampoPrx;
import SmartGrid.IngestaPrx;
import SmartGrid.Lectura;
import SmartGrid.ReporteCampo;
import com.zeroc.Ice.Util;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Llama Ingesta.recibirLote del proxy configurado: una llamada sincrona por lote, SIN reintentos
 * (el destino podria haber persistido antes de fallar). Una excepcion deja el lote sin confirmar.
 */
public class CanalDirecto implements CanalEnvio {
    private static final int ERRORES_A_IMPRIMIR = 3;

    private volatile IngestaPrx proxy;
    private final String idCorrida;
    private final AtomicLong errores = new AtomicLong();

    public CanalDirecto(IngestaPrx proxy, String idCorrida) {
        this.proxy = proxy;
        this.idCorrida = idCorrida;
    }

    /** Lo usa CanalDistribuido cuando vuelve a localizar la ingesta. */
    void cambiarProxy(IngestaPrx nuevo) {
        this.proxy = nuevo;
    }

    @Override
    public ResultadoEnvio enviar(Lectura[] lote) {
        long inicio = System.nanoTime();
        try {
            int aceptadas = proxy.recibirLote(idCorrida, lote);
            return ResultadoEnvio.exito(lote.length, aceptadas, System.nanoTime() - inicio);
        } catch (Exception e) {                    // incluye SmartGrid.ErrorAmi y las excepciones locales de Ice
            long n = errores.incrementAndGet();
            if (n <= ERRORES_A_IMPRIMIR) {
                System.err.println("[canal] recibirLote fallo (" + n + "): " + e);
            }
            return ResultadoEnvio.fallo(lote.length, System.nanoTime() - inicio);
        }
    }

    /**
     * R1.3 contra el monolito: GestorReportesCampo vive en el mismo adaptador que la ingesta, asi que se usa la misma
     * direccion con la identidad "GestorReportesCampo".
     */
    @Override
    public boolean registrarReporte(ReporteCampo reporte) {
        return registrarEn(GestorReportesCampoPrx.uncheckedCast(proxy.ice_identity(Util.stringToIdentity("GestorReportesCampo"))), reporte);
    }

    static boolean registrarEn(GestorReportesCampoPrx gestor, ReporteCampo reporte) {
        try {
            gestor.registrarReporte(reporte);
            return true;
        } catch (Exception e) {                    // ErrorAmi o excepcion local de Ice
            System.err.println("[canal] registrarReporte fallo: " + e);
            return false;
        }
    }

    @Override
    public void cerrar() {
        // el communicator lo cierra quien lo creo
    }
}
