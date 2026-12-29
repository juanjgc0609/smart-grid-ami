package ami.cliente.control;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.Rol;
import SmartGrid.ServicioNoDisponible;
import SmartGrid.Sesion;
import ami.cliente.modelo.ModeloRed;
import ami.cliente.modelo.ResumenMes;
import ami.cliente.red.ServiciosOperador;
import ami.cliente.red.VigilanteSuscripcion;
import ami.cliente.vista.Vista;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// MVC, Controlador: interpreta los comandos del operador y coordina modelo, vista y servicios.
// No imprime (todo sale por la Vista) ni conoce proxies ICE (usa ServiciosOperador).
public class ControladorOperador {

    private final ModeloRed modelo;
    private final Vista vista;
    private final ServiciosOperador servicios;
    private volatile Sesion sesion;
    private final Object candadoSesion = new Object();
    private volatile VigilanteSuscripcion vigilante;       // se crea en cada login con las credenciales escritas
    private ScheduledExecutorService planificador;          // un hilo; revisa la suscripcion cada periodoSeg

    public ControladorOperador(ModeloRed modelo, Vista vista, ServiciosOperador servicios) {
        this.modelo = modelo;
        this.vista = vista;
        this.servicios = servicios;
    }

    // Procesa una linea. Devuelve false cuando hay que terminar el programa.
    public boolean procesar(String linea) {
        String[] t = linea.trim().split("\\s+");
        String comando = t[0].toLowerCase();
        if (comando.isEmpty()) {
            return true;
        }
        try {
            switch (comando) {
                case "login" -> login(t);
                case "estado" -> {
                    exigirSesion();
                    vista.mostrarResumen(modelo.resumenPorCircuito(), modelo.contadores());
                }
                case "transformadores" -> {
                    exigirSesion();
                    String filtro = t.length > 1 ? t[1] : "";
                    vista.mostrarTransformadores(filtro.isEmpty() ? "Transformadores" : "Transformadores: " + filtro,
                            modelo.transformadores(filtro));
                }
                case "alertas" -> {
                    exigirSesion();
                    vista.mostrarAlertas(modelo.ultimasAlertas());
                }
                case "refrescar" -> {
                    exigirSesion();
                    modelo.aplicarFoto(servicios.consultarEstado());
                }
                case "balance" -> balance(t);
                case "ayuda" -> vista.mostrarAyuda();
                case "salir" -> {
                    salir();
                    vista.mostrarMensaje("Hasta luego.");
                    return false;
                }
                default -> vista.mostrarError("Comando desconocido: " + comando + " (escriba 'ayuda')");
            }
        } catch (AccesoDenegado e) {
            vista.mostrarError("Acceso denegado: " + e.razon);
        } catch (ServicioNoDisponible e) {
            vista.mostrarError("Servicio no disponible: " + e.razon);
        } catch (ErrorAmi e) {
            vista.mostrarError("Error del servicio: " + e.razon);
        }
        return true;
    }

    private void login(String[] t) throws ErrorAmi {
        synchronized (candadoSesion) {   // no mezclar un login con una revision del vigilante
            loginSincronizado(t);
        }
    }

    private void loginSincronizado(String[] t) throws ErrorAmi {
        if (t.length != 3) {
            vista.mostrarError("Uso: login <usuario> <clave>");
            return;
        }
        if (sesion != null) {
            if (vigilante != null) {
                vigilante.detener();
            }
            servicios.cerrar();   // una sola sesion a la vez
            vigilante = null;
            sesion = null;
        }
        Sesion s = servicios.iniciarSesion(t[1], t[2]);
        sesion = s;
        vista.mostrarSesion(s);
        modelo.aplicarFoto(servicios.suscribir());   // la vista se entera por el OyenteModelo
        // Tolerancia a fallos: si el servicio de estado se reinicia, el vigilante re-suscribe (usa estas credenciales)
        vigilante = new VigilanteSuscripcion(servicios, modelo, t[1], t[2], vista::mostrarError, vista::mostrarMensaje);
    }

    // Cierre ordenado: el vigilante no debe re-loguear mientras (ni despues de que) cerramos.
    private void salir() {
        VigilanteSuscripcion v = vigilante;
        if (v != null) {
            v.detener();                 // marca "cerrando": una revision en curso no vuelve a iniciar sesion
        }
        detenerVigilancia();             // shutdownNow + espera corta a que termine la revision en curso
        synchronized (candadoSesion) {   // ninguna revision puede estar a medias aqui
            vigilante = null;
            servicios.cerrar();
            sesion = null;
        }
    }

    // Revisa la suscripcion cada periodoSeg segundos (0 = sin vigilancia). Un solo hilo, daemon.
    public synchronized void iniciarVigilancia(int periodoSeg) {
        if (periodoSeg <= 0 || planificador != null) {
            return;
        }
        planificador = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread h = new Thread(r, "vigilante-suscripcion");
            h.setDaemon(true);
            return h;
        });
        planificador.scheduleWithFixedDelay(this::revisarConexion, periodoSeg, periodoSeg, TimeUnit.SECONDS);
    }

    public void detenerVigilancia() {
        ScheduledExecutorService p;
        synchronized (this) {
            p = planificador;
            planificador = null;
        }
        if (p != null) {
            p.shutdownNow();
            try {
                p.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // Una revision de la suscripcion (el planificador la llama; las pruebas, directamente).
    public void revisarConexion() {
        synchronized (candadoSesion) {
            VigilanteSuscripcion v = vigilante;
            if (v != null) {
                v.revisar();
            }
        }
    }

    private void exigirSesion() throws AccesoDenegado {
        if (sesion == null) {
            throw new AccesoDenegado("Primero inicie sesion con: login <usuario> <clave>");
        }
    }

    private void balance(String[] t) throws ErrorAmi {
        exigirSesion();
        if (t.length < 3 || t.length > 4) {
            vista.mostrarError("Uso: balance <mesDesde> <mesHasta> [trabajadores]");
            return;
        }
        // Cortesia: el servicio es quien manda (tambien responde AccesoDenegado), pero evitamos la llamada inutil.
        if (sesion.rol == Rol.Operador) {
            throw new AccesoDenegado("El balance anual es solo para analistas");
        }
        int desde;
        int hasta;
        int trabajadores = 0;   // 0 = que decida el servicio
        try {
            desde = Integer.parseInt(t[1]);
            hasta = Integer.parseInt(t[2]);
            if (t.length == 4) {
                trabajadores = Integer.parseInt(t[3]);
            }
        } catch (NumberFormatException e) {
            vista.mostrarError("Los meses y los trabajadores deben ser numeros");
            return;
        }
        if (desde < 1 || hasta > 12 || desde > hasta) {
            vista.mostrarError("Meses validos: 1 a 12 y mesDesde <= mesHasta");
            return;
        }
        ParametrosAnalitica p = new ParametrosAnalitica(desde, hasta, new String[0], trabajadores);
        vista.mostrarMensaje("Balance de los meses " + desde + " a " + hasta + " en curso (puede tardar; la consola sigue disponible)...");
        // Llamada asincrona: el resultado se muestra cuando termine, sin bloquear la lectura de comandos.
        servicios.ejecutarBalanceAnual(p).whenComplete((resultado, error) -> {
            if (error == null) {
                vista.mostrarResultadoBalance(resultado, ResumenMes.desde(resultado));
                return;
            }
            Throwable causa = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (causa instanceof AccesoDenegado a) {
                vista.mostrarError("Acceso denegado: " + a.razon);
            } else if (causa instanceof ErrorAmi e) {
                vista.mostrarError("Fallo el balance: " + e.razon);
            } else {
                vista.mostrarError("Fallo el balance: " + causa);
            }
        });
    }
}
