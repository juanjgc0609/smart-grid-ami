package ami.cliente.control;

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
import ami.cliente.modelo.ResumenCircuito;
import ami.cliente.modelo.ResumenMes;
import ami.cliente.red.ServiciosOperador;
import ami.cliente.vista.Vista;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// Pruebas del Controlador con un doble de ServiciosOperador y una Vista que solo anota lo que le piden.
class ControladorOperadorTest {

    private static class VistaGrabadora implements Vista {
        final List<String> mensajes = new ArrayList<>();
        final List<String> errores = new ArrayList<>();
        int resumenes = 0;
        int sesiones = 0;
        int balances = 0;
        List<EstadoTransformador> ultimaLista = null;

        @Override public void mostrarPrompt() { }
        @Override public void mostrarAyuda() { mensajes.add("ayuda"); }
        @Override public void mostrarMensaje(String texto) { mensajes.add(texto); }
        @Override public void mostrarError(String texto) { errores.add(texto); }
        @Override public void mostrarSesion(Sesion sesion) { sesiones++; }
        @Override public void mostrarResumen(List<ResumenCircuito> c, Map<EstadoOperativo, Integer> t) { resumenes++; }
        @Override public void mostrarTransformadores(String titulo, List<EstadoTransformador> lista) { ultimaLista = lista; }
        @Override public void mostrarAlertas(List<EstadoTransformador> alertas) { ultimaLista = alertas; }
        @Override public void mostrarResultadoBalance(ResultadoAnalitica r, List<ResumenMes> t) { balances++; }
        @Override public void fotoAplicada(int transformadores) { }
        @Override public void alertaNueva(EstadoTransformador alerta) { }
    }

    private static class ServiciosDoble implements ServiciosOperador {
        Rol rol = Rol.Operador;
        boolean claveValida = true;
        boolean caido = false;
        int cierres = 0;
        boolean vigente = true;
        int suscripciones = 0;
        int llamadasBalance = 0;
        ParametrosAnalitica ultimosParametros;
        CompletableFuture<ResultadoAnalitica> futuro = new CompletableFuture<>();

        @Override
        public Sesion iniciarSesion(String usuario, String clave) throws ErrorAmi {
            if (caido) {
                throw new ServicioNoDisponible("sin conexion");
            }
            if (!claveValida) {
                throw new AccesoDenegado("Credenciales invalidas");
            }
            return new Sesion("tok", usuario, rol, new String[] {"Zona A"});
        }

        @Override
        public EstadoTransformador[] suscribir() {
            suscripciones++;
            vigente = true;
            return new EstadoTransformador[] {
                ServidorFalso.estado("T-101", "MT-01", "Zona A", EstadoOperativo.Normal, "NORMAL", 1, 0),
                ServidorFalso.estado("T-102", "MT-01", "Zona A", EstadoOperativo.Critico, "TAMPER", 1, 0)};
        }

        @Override
        public boolean suscripcionVigente() {
            return vigente;
        }

        @Override
        public EstadoTransformador[] consultarEstado() {
            int antes = suscripciones;
            boolean v = vigente;
            EstadoTransformador[] foto = suscribir();   // la consulta no cuenta como suscripcion
            suscripciones = antes;
            vigente = v;
            return foto;
        }

        @Override
        public CompletableFuture<ResultadoAnalitica> ejecutarBalanceAnual(ParametrosAnalitica p) {
            llamadasBalance++;
            ultimosParametros = p;
            return futuro;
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

    private ModeloRed modelo;
    private VistaGrabadora vista;
    private ServiciosDoble servicios;
    private ControladorOperador controlador;

    @BeforeEach
    void preparar() {
        modelo = new ModeloRed(10);
        vista = new VistaGrabadora();
        servicios = new ServiciosDoble();
        controlador = new ControladorOperador(modelo, vista, servicios);
    }

    @Test
    void sinSesionLosComandosSeNiegan() {
        assertTrue(controlador.procesar("estado"));
        assertTrue(controlador.procesar("alertas"));
        assertTrue(controlador.procesar("balance 1 2"));
        assertEquals(3, vista.errores.size());
        assertTrue(vista.errores.get(0).contains("Acceso denegado"));
        assertEquals(0, vista.resumenes);
    }

    @Test
    void revisarConexionResuscribeTrasUnFalloDelServicioDeEstado() {
        controlador.revisarConexion();   // sin login no hay vigilante: no hace nada
        assertEquals(0, servicios.suscripciones);
        controlador.procesar("login operador01 operador01");
        controlador.revisarConexion();   // todo bien: no re-suscribe
        assertEquals(1, servicios.suscripciones);
        servicios.vigente = false;       // el servicio de estado se reinicio
        controlador.revisarConexion();
        assertEquals(2, servicios.suscripciones);
        assertEquals(1, modelo.fotosRecibidas());   // la de login; la re-suscripcion se cuenta aparte
        assertEquals(1, modelo.resuscripciones());
        assertTrue(vista.mensajes.stream().anyMatch(m -> m.contains("Reconectado")));
    }

    @Test
    void despuesDeSalirLaRevisionYaNoHaceNada() {
        controlador.procesar("login operador01 operador01");
        servicios.vigente = false;
        controlador.procesar("salir");
        int suscripciones = servicios.suscripciones;
        controlador.revisarConexion();   // el vigilante ya no existe: no re-suscribe ni re-loguea
        assertEquals(suscripciones, servicios.suscripciones);
        assertEquals(1, servicios.cierres);
    }

    @Test
    void loginAplicaLaFotoYPermiteConsultar() {
        controlador.procesar("login operador01 operador01");
        assertEquals(1, vista.sesiones);
        assertEquals(2, modelo.cantidad());
        controlador.procesar("estado");
        assertEquals(1, vista.resumenes);
        controlador.procesar("transformadores T-101");
        assertEquals(1, vista.ultimaLista.size());
        controlador.procesar("alertas");   // la foto no genera alertas del modelo: solo cambios posteriores
        assertTrue(vista.errores.isEmpty());
    }

    @Test
    void loginConClaveMalaMuestraErrorYNoAbreSesion() {
        servicios.claveValida = false;
        controlador.procesar("login operador01 mala");
        assertEquals(1, vista.errores.size());
        assertTrue(vista.errores.get(0).contains("Acceso denegado"));
        controlador.procesar("estado");
        assertEquals(2, vista.errores.size());   // sigue sin sesion
    }

    @Test
    void servicioCaidoSeAvisaSinTerminarElPrograma() {
        servicios.caido = true;
        assertTrue(controlador.procesar("login operador01 operador01"));
        assertTrue(vista.errores.get(0).contains("Servicio no disponible"));
    }

    @Test
    void loginUsoIncorrectoYComandoDesconocido() {
        assertTrue(controlador.procesar("login solouno"));
        assertTrue(controlador.procesar("volar"));
        assertEquals(2, vista.errores.size());
        assertTrue(vista.errores.get(1).contains("volar"));
    }

    @Test
    void lineaVaciaNoHaceNadaYSalirTermina() {
        assertTrue(controlador.procesar("   "));
        assertTrue(vista.errores.isEmpty());
        assertFalse(controlador.procesar("salir"));
        assertEquals(1, servicios.cierres);
    }

    @Test
    void unSegundoLoginCierraLaSesionAnterior() {
        controlador.procesar("login operador01 operador01");
        controlador.procesar("login operador02 operador02");
        assertEquals(1, servicios.cierres);
        assertEquals(2, vista.sesiones);
    }

    @Test
    void elOperadorNoPuedePedirBalance() {
        controlador.procesar("login operador01 operador01");
        controlador.procesar("balance 1 3");
        assertEquals(0, servicios.llamadasBalance);
        assertTrue(vista.errores.get(0).contains("solo para analistas"));
    }

    @Test
    void balanceValidaArgumentosYMuestraElResultadoAlTerminar() {
        servicios.rol = Rol.Analista;
        controlador.procesar("login analista01 analista01");
        controlador.procesar("balance 3 1");
        controlador.procesar("balance 1 13");
        controlador.procesar("balance a b");
        controlador.procesar("balance 1");
        assertEquals(4, vista.errores.size());
        assertEquals(0, servicios.llamadasBalance);

        controlador.procesar("balance 1 3 2");
        assertEquals(1, servicios.llamadasBalance);
        assertEquals(1, servicios.ultimosParametros.mesDesde);
        assertEquals(3, servicios.ultimosParametros.mesHasta);
        assertEquals(2, servicios.ultimosParametros.trabajadores);
        assertEquals(0, vista.balances);         // todavia no termina: la consola sigue libre
        ResultadoAnalitica r = new ResultadoAnalitica();
        r.porCircuito = new SmartGrid.BalanceCircuito[0];
        servicios.futuro.complete(r);
        assertEquals(1, vista.balances);
    }

    @Test
    void unFalloAsincronoDelBalanceSeMuestraComoError() {
        servicios.rol = Rol.Analista;
        controlador.procesar("login analista01 analista01");
        controlador.procesar("balance 1 2");
        servicios.futuro.completeExceptionally(new AccesoDenegado("Solo analistas"));
        assertEquals(1, vista.errores.size());
        assertTrue(vista.errores.get(0).contains("Acceso denegado"));
    }
}
