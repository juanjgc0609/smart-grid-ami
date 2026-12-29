package ami.cliente.red;

import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Sesion;
import java.util.concurrent.CompletableFuture;

// Lo unico que el controlador necesita de la red. Asi no depende de proxies ICE y se puede probar con un doble.
// Los fallos de conexion salen como SmartGrid.ServicioNoDisponible; la falta de permiso como AccesoDenegado
// (ambas son subtipos de ErrorAmi).
public interface ServiciosOperador {
    Sesion iniciarSesion(String usuario, String clave) throws ErrorAmi;

    // Registra el callback y devuelve la foto inicial. Requiere sesion iniciada.
    EstadoTransformador[] suscribir() throws ErrorAmi;

    EstadoTransformador[] consultarEstado() throws ErrorAmi;

    // false si desde la ultima suscripcion hubo un fallo de conexion con el servicio de estado: el servicio pudo
    // reiniciarse y haber olvidado nuestro observador (lo usa VigilanteSuscripcion).
    default boolean suscripcionVigente() {
        return true;
    }

    // Llamada larga: devuelve un futuro (invocacion asincrona ICE) para no congelar la consola.
    CompletableFuture<ResultadoAnalitica> ejecutarBalanceAnual(ParametrosAnalitica p);

    BalanceTransformador[] consultarBalance(String idCorrida, int mes) throws ErrorAmi;

    // Cancela la suscripcion y cierra la sesion (si fallan, se ignora: ya nos vamos).
    void cerrar();
}
