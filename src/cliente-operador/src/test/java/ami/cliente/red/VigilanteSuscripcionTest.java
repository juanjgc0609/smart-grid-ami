package ami.cliente.red;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.ServicioNoDisponible;
import SmartGrid.Sesion;
import ami.cliente.falso.ServidorFalso;
import ami.cliente.modelo.ModeloRed;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// El vigilante se prueba llamando a revisar() directamente: sin hilos ni esperas.
class VigilanteSuscripcionTest {

    // Servicio falso que se puede "caer" y "reiniciar" (el reinicio olvida al observador y la sesion).
    private static class ServiciosFalsos implements ServiciosOperador {
        boolean caido = false;
        boolean sesionValida = true;
        boolean vigente = true;
        int suscripciones = 0;
        int inicios = 0;
        int cierres = 0;
        int intentosSuscribir = 0;
        String razonDenegado = "sesion invalida";
        boolean falloSuscribir = false;
        Runnable alConsultar = null;

        @Override
        public Sesion iniciarSesion(String usuario, String clave) throws ErrorAmi {
            if (caido) {
                throw new ServicioNoDisponible("caido");
            }
            inicios++;
            sesionValida = true;
            return new Sesion("tok" + inicios, usuario, Rol.Operador, new String[] {"Zona A"});
        }

        @Override
        public EstadoTransformador[] suscribir() throws ErrorAmi {
            intentosSuscribir++;
            if (falloSuscribir) {
                throw new ServicioNoDisponible("suscribir fallo");
            }
            if (caido) {
                throw new ServicioNoDisponible("caido");
            }
            if (!sesionValida) {
                throw new AccesoDenegado(razonDenegado);
            }
            suscripciones++;
            vigente = true;
            return new EstadoTransformador[] {
                ServidorFalso.estado("T-101", "MT-01", "Zona A", EstadoOperativo.Normal, "NORMAL", 1, 0)};
        }

        @Override
        public EstadoTransformador[] consultarEstado() throws ErrorAmi {
            if (alConsultar != null) {
                alConsultar.run();
            }
            if (caido) {
                throw new ServicioNoDisponible("caido");
            }
            if (!sesionValida) {
                throw new AccesoDenegado(razonDenegado);
            }
            return new EstadoTransformador[0];
        }

        @Override
        public boolean suscripcionVigente() {
            return vigente;
        }

        @Override
        public CompletableFuture<ResultadoAnalitica> ejecutarBalanceAnual(ParametrosAnalitica p) {
            return new CompletableFuture<>();
        }

        @Override
        public BalanceTransformador[] consultarBalance(String idCorrida, int mes) {
            return new BalanceTransformador[0];
        }

        @Override
        public void cerrar() {
            cierres++;
        }
    }

    private ServiciosFalsos servicios;
    private ModeloRed modelo;
    private List<String> perdidas;
    private List<String> reconexiones;
    private VigilanteSuscripcion vigilante;

    @BeforeEach
    void preparar() {
        servicios = new ServiciosFalsos();
        modelo = new ModeloRed(10);
        perdidas = new ArrayList<>();
        reconexiones = new ArrayList<>();
        vigilante = new VigilanteSuscripcion(servicios, modelo, "operador01", "clave", perdidas::add, reconexiones::add);
    }

    @Test
    void sinFalloNoHaceNada() {
        vigilante.revisar();
        vigilante.revisar();
        assertEquals(0, servicios.suscripciones);
        assertTrue(perdidas.isEmpty() && reconexiones.isEmpty());
        assertEquals(0, modelo.resuscripciones());
    }

    @Test
    void perdidaReintentoYResuscripcionAplicanLaFoto() {
        servicios.caido = true;
        vigilante.revisar();                       // pierde: avisa una vez y no puede re-suscribir
        vigilante.revisar();                       // sigue caido: no repite el aviso
        assertEquals(1, perdidas.size());
        assertTrue(vigilante.desconectado());
        assertEquals(0, modelo.resuscripciones());

        servicios.caido = false;                   // el servicio vuelve
        vigilante.revisar();
        assertEquals(1, servicios.suscripciones);
        assertEquals(1, modelo.resuscripciones());  // foto nueva aplicada
        assertEquals(1, modelo.cantidad());
        assertEquals(1, reconexiones.size());
        assertFalse(vigilante.desconectado());

        vigilante.revisar();                       // ya conectado: no vuelve a suscribir
        assertEquals(1, servicios.suscripciones);
    }

    @Test
    void reinicioRapidoConPingExitosoResuscribeSiHuboFallo() {
        servicios.vigente = false;                 // ConexionServicios vio un fallo de conexion; el ping de ahora responde
        vigilante.revisar();
        assertEquals(1, servicios.suscripciones);
        assertEquals(1, reconexiones.size());
        assertTrue(perdidas.isEmpty());
    }

    @Test
    void sesionExpiradaVuelveAIniciarSesion() {
        servicios.sesionValida = false;            // la instancia nueva no conoce el token
        vigilante.revisar();
        assertEquals(1, servicios.inicios);        // nuevo login con las credenciales guardadas
        assertEquals(1, servicios.suscripciones);
        assertEquals(1, modelo.resuscripciones());
        assertEquals(1, reconexiones.size());
    }

    @Test
    void sesionExpiradaConClaveRechazadaMuestraElError() {
        servicios.sesionValida = false;
        ServiciosFalsos rechaza = new ServiciosFalsos() {
            @Override
            public Sesion iniciarSesion(String u, String c) throws ErrorAmi {
                throw new AccesoDenegado("Credenciales invalidas");
            }
        };
        rechaza.sesionValida = false;
        VigilanteSuscripcion v = new VigilanteSuscripcion(rechaza, modelo, "operador01", "mala", perdidas::add, reconexiones::add);
        v.revisar();
        assertEquals(1, perdidas.size());
        assertTrue(perdidas.get(0).contains("Credenciales invalidas"));
        assertTrue(v.desconectado());
    }

    @Test
    void estadoRedCaidoEnDistribuidaNoAbreSesionesEnBucle() {
        servicios.sesionValida = false;
        servicios.razonDenegado = "estado de red no disponible";   // lo que devuelve ProxyAccesoEstadoRed
        for (int i = 0; i < 5; i++) {
            vigilante.revisar();
        }
        assertEquals(0, servicios.inicios);        // nunca re-loguea: no es sesion invalida
        assertEquals(0, servicios.cierres);
        assertEquals(1, perdidas.size());          // y avisa una sola vez
        assertTrue(vigilante.desconectado());
    }

    @Test
    void sesionInvalidaPersistenteSoloRelogueaUnaVezPorCiclo() {
        servicios.sesionValida = false;
        ServiciosFalsos sigueInvalida = new ServiciosFalsos() {
            @Override
            public Sesion iniciarSesion(String u, String c) throws ErrorAmi {
                inicios++;                          // el login "funciona" pero la sesion sigue sin servir
                return new Sesion("t", u, Rol.Operador, new String[0]);
            }
        };
        sigueInvalida.sesionValida = false;
        VigilanteSuscripcion v = new VigilanteSuscripcion(sigueInvalida, modelo, "operador01", "clave", perdidas::add, reconexiones::add);
        for (int i = 0; i < 4; i++) {
            v.revisar();
        }
        assertEquals(1, sigueInvalida.inicios);
        assertEquals(1, sigueInvalida.cierres);    // cerro la sesion anterior antes de abrir la nueva
    }

    @Test
    void reloginCierraLaSesionAnteriorYDespuesPuedeVolverAReloguear() {
        servicios.sesionValida = false;
        vigilante.revisar();
        assertEquals(1, servicios.inicios);
        assertEquals(1, servicios.cierres);
        assertFalse(vigilante.desconectado());     // reconectado: el ciclo se reinicia
        servicios.sesionValida = false;            // otra caida mas adelante
        vigilante.revisar();
        assertEquals(2, servicios.inicios);
    }

    @Test
    void falloAlSuscribirDejaPerdidaYReintentaEnLaSiguienteRevision() {
        servicios.vigente = false;
        servicios.falloSuscribir = true;
        vigilante.revisar();
        vigilante.revisar();
        assertEquals(2, servicios.intentosSuscribir);   // reintenta en cada revision
        assertEquals(1, perdidas.size());               // pero avisa una vez
        assertTrue(vigilante.desconectado());
        assertEquals(0, servicios.inicios);

        servicios.falloSuscribir = false;
        vigilante.revisar();
        assertFalse(vigilante.desconectado());
        assertEquals(1, reconexiones.size());
    }

    @Test
    void apagadoDuranteRevisarNoVuelveAIniciarSesion() {
        servicios.sesionValida = false;
        servicios.alConsultar = vigilante::detener;    // el operador escribe "salir" en medio de la revision
        vigilante.revisar();
        assertEquals(0, servicios.inicios);
        assertEquals(0, servicios.cierres);
        assertEquals(0, servicios.suscripciones);
        vigilante.revisar();                           // ya detenido: ni siquiera consulta
        assertEquals(0, servicios.inicios);
    }
}
