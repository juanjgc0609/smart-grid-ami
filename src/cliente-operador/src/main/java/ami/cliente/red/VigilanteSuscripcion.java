package ami.cliente.red;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.ServicioNoDisponible;
import ami.cliente.modelo.ModeloRed;
import java.util.function.Consumer;

// Tolerancia a fallos del Observer: detecta que el servicio de estado se cayo o se reinicio y vuelve a suscribir.
// Quien lo usa llama a revisar() cada Cliente.VigilanciaSeg segundos (un ScheduledExecutorService de un hilo).
// Criterio simple y correcto: cada revision "pregunta" con consultarEstado(). Se re-suscribe SIEMPRE que
//   (a) la pregunta falle (el servicio no responde), o
//   (b) ConexionServicios haya visto un fallo de conexion con el servicio de estado desde la ultima suscripcion
//       (suscripcionVigente() == false), aunque la pregunta de ahora funcione.
// (b) cubre el caso peligroso: tras reiniciar estado-red, la pregunta responde bien contra la INSTANCIA NUEVA,
// pero esa instancia no conoce nuestro observador; el fallo anterior delata el cambio de instancia.
// Si la sesion ya no existe en la instancia nueva (AccesoDenegado), se inicia sesion otra vez con las
// credenciales que el operador escribio en "login" (solo viven en memoria) y se suscribe de nuevo.
// Limite conocido: si el reinicio es tan rapido que ninguna llamada llega a fallar, no se detecta;
// tampoco si el servicio retira al observador por timeout de callback sin reiniciarse.
public class VigilanteSuscripcion {

    private final ServiciosOperador servicios;
    private final ModeloRed modelo;
    private final String usuario;
    private final String clave;
    private final Consumer<String> alPerder;        // aviso de desconexion (la vista lo muestra como error)
    private final Consumer<String> alReconectar;    // aviso de "reconectado"
    private boolean perdida = false;                // hay que re-suscribir
    private boolean reloginHecho = false;           // maximo un re-login por ciclo de perdida (hasta reconectar)
    private String ultimoAviso = "";                // para no repetir el mismo aviso en cada revision
    private volatile boolean cerrando = false;      // el operador esta saliendo: no iniciar sesiones nuevas

    public VigilanteSuscripcion(ServiciosOperador servicios, ModeloRed modelo, String usuario, String clave,
                                Consumer<String> alPerder, Consumer<String> alReconectar) {
        this.servicios = servicios;
        this.modelo = modelo;
        this.usuario = usuario;
        this.clave = clave;
        this.alPerder = alPerder;
        this.alReconectar = alReconectar;
    }

    public synchronized boolean desconectado() {
        return perdida;
    }

    // Sin synchronized a proposito: debe poder llamarse mientras revisar() esta en curso.
    public void detener() {
        cerrando = true;
    }

    // ProxyAccesoEstadoRed (distribuida) convierte la caida de estado-red en AccesoDenegado("... no disponible"):
    // eso no es una sesion invalida, y volver a iniciar sesion no lo arregla.
    private static boolean esServicioCaido(AccesoDenegado e) {
        return e.razon != null && e.razon.toLowerCase().contains("no disponible");
    }

    // Una revision. Se puede llamar directamente (pruebas) o desde el planificador.
    public synchronized void revisar() {
        if (cerrando) {
            return;
        }
        try {
            servicios.consultarEstado();
            if (!servicios.suscripcionVigente()) {
                perdida = true;
            }
        } catch (ErrorAmi e) {      // ServicioNoDisponible, AccesoDenegado (sesion invalida) u otro
            perdida = true;
        }
        if (!perdida || cerrando) {
            return;
        }
        try {
            EstadoTransformador[] foto;
            try {
                foto = servicios.suscribir();
            } catch (AccesoDenegado e) {          // sesion expirada o inexistente en la instancia nueva
                if (esServicioCaido(e) || reloginHecho || cerrando) {
                    throw e;                      // no es sesion invalida, ya se re-logueo, o nos vamos
                }
                servicios.cerrar();               // cierra la sesion anterior (si se puede) antes de abrir otra
                servicios.iniciarSesion(usuario, clave);
                reloginHecho = true;
                foto = servicios.suscribir();
            }
            modelo.aplicarFotoResuscripcion(foto);  // estado actual: la vista se entera por el OyenteModelo
            perdida = false;
            reloginHecho = false;
            ultimoAviso = "";
            alReconectar.accept("Reconectado: suscripcion restablecida (" + foto.length + " transformadores).");
        } catch (ServicioNoDisponible e) {
            avisarPerdida("Conexion con el servicio de estado perdida; reintentando (" + e.razon + ")");
        } catch (ErrorAmi e) {
            avisarPerdida("No se pudo restablecer la suscripcion: " + e.razon);
        }
    }

    private void avisarPerdida(String texto) {
        if (!texto.equals(ultimoAviso)) {
            ultimoAviso = texto;
            alPerder.accept(texto);
        }
    }
}
