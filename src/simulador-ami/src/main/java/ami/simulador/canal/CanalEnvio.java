package ami.simulador.canal;

import SmartGrid.Lectura;
import SmartGrid.ReporteCampo;
import SmartGrid.SenalCritica;

/**
 * Por donde el simulador entrega los lotes de datagramas al sistema bajo prueba.
 * Las implementaciones deben ser seguras entre hilos: varios emisores comparten un mismo canal.
 */
public interface CanalEnvio {
    /** Envia un lote de lecturas normales. Nunca lanza excepcion: un error se devuelve como fallo. */
    ResultadoEnvio enviar(Lectura[] lote);

    /**
     * Envia un lote de lecturas CRITICAS (LAST_GASP, TAMPER...) por la ruta SIN garantia: igual a enviar().
     * Es la ruta que usa el monolito (no tiene ruta confiable; sin reintentos). En la arquitectura distribuida las
     * criticas NO pasan por aqui: las entrega el EmisorConfiable con entregarConfiable().
     */
    default ResultadoEnvio enviarCriticos(Lectura[] lote) {
        return enviar(lote);
    }

    /** El numero de intento llega a CanalConFallos para que cada reintento sortee de nuevo su fallo. */
    default ResultadoEnvio enviar(Lectura[] lote, int intento) { return enviar(lote); }
    default ResultadoEnvio enviarCriticos(Lectura[] lote, int intento) { return enviarCriticos(lote); }

    /**
     * Ruta CONFIABLE (Reliable Messaging): entrega senales criticas con identificador y devuelve los ids que el
     * receptor confirmo. No reintenta: el reintento es del EmisorConfiable. "intento" (>= 1) es el numero de intento
     * de todas las senales del lote. Nunca lanza excepcion. Por defecto no esta soportada (monolito y CanalDirecto).
     */
    default ResultadoConfiable entregarConfiable(SenalCritica[] senales, int intento) {
        return ResultadoConfiable.fallido();
    }

    /**
     * Reporte de la cuadrilla (R1.3): una llamada GestorReportesCampo.registrarReporte. Devuelve true si el servidor
     * lo acepto. Nunca lanza excepcion. No forma parte del flujo de datagramas ni de las metricas de la corrida.
     */
    default boolean registrarReporte(ReporteCampo reporte) {
        return false;
    }

    /** Libera recursos propios del canal (no cierra el communicator de Ice). */
    void cerrar();
}
