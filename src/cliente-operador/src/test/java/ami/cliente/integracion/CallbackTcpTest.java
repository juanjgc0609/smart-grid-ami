package ami.cliente.integracion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.Sesion;
import ami.cliente.falso.ServidorFalso;
import ami.cliente.modelo.ModeloRed;
import ami.cliente.red.ConexionServicios;
import ami.cliente.red.RegistroLatencias;
import ami.cliente.sonda.SondaLatencia;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Integracion con TCP real en localhost: el servidor falso escucha en un puerto libre (no el 11000) y
// el cliente abre su propio adaptador de callbacks, tambien en un puerto libre. El servidor llama de vuelta
// al cliente por esa conexion, igual que el monolito.
class CallbackTcpTest {

    private static void esperar(BooleanSupplier condicion) throws InterruptedException {
        long limite = System.currentTimeMillis() + 5000;
        while (!condicion.getAsBoolean() && System.currentTimeMillis() < limite) {
            Thread.sleep(20);
        }
    }

    private static Properties propiedadesCliente(ServidorFalso servidor) {
        Properties p = Util.createProperties();
        p.setProperty("Cliente.Modo", "directo");
        p.setProperty("Sesion.Proxy", servidor.proxy("GestorSesion"));
        p.setProperty("EstadoRed.Proxy", servidor.proxy("ServicioEstadoRed"));
        p.setProperty("Analitica.Proxy", servidor.proxy("ServicioAnalitica"));
        p.setProperty("Callback.Endpoints", "tcp -h 127.0.0.1");   // puerto libre, solo localhost
        return p;
    }

    @Test
    // Prueba el callback ICE por TCP real de extremo a extremo con un servidor falso que filtra por zona
    // (el filtro lo hace ServidorFalso.disparar; no se prueba aqui el filtro real de TableroEstado).
    void elCallbackLlegaPorTcpDeExtremoAExtremoConServidorFalsoQueFiltraPorZona() throws Exception {
        try (ServidorFalso servidor = new ServidorFalso("tcp -h 127.0.0.1 -p 0")) {
            InitializationData datos = new InitializationData();
            datos.properties = propiedadesCliente(servidor);
            try (Communicator com = Util.initialize(datos)) {
                ObjectAdapter adaptador = com.createObjectAdapter("Callback");
                adaptador.activate();
                ModeloRed modelo = new ModeloRed(10);
                RegistroLatencias latencias = new RegistroLatencias(100);
                ConexionServicios c = new ConexionServicios(com, adaptador, modelo, latencias);

                Sesion s = c.iniciarSesion("operador01", "operador01");     // Zona A
                assertEquals("Zona A", s.zonas[0]);
                modelo.aplicarFoto(c.suscribir());
                assertEquals(2, modelo.cantidad());                          // solo los 2 de su zona
                assertEquals(1, servidor.cantidadSuscriptores());

                long ahora = System.currentTimeMillis();
                // El servidor falso solo entrega a cada suscriptor los cambios de su zona: T-201 (Zona B) no
                // debe llegar a este operador; T-101 (Zona A) si.
                servidor.disparar(ServidorFalso.estado("T-201", "MT-02", "Zona B", EstadoOperativo.Critico, "TAMPER", 2000, ahora));
                servidor.disparar(ServidorFalso.estado("T-101", "MT-01", "Zona A", EstadoOperativo.Critico, "TAMPER", 2000, ahora));
                // Se espera sobre el modelo: se actualiza bajo un solo synchronized, despues de registrar la latencia.
                esperar(() -> modelo.cambiosAplicados() >= 1);
                assertEquals(1, modelo.cambiosAplicados());

                assertEquals(1, latencias.cantidad());
                assertEquals("T-101", latencias.copia().get(0).transformerId());
                assertEquals(EstadoOperativo.Critico, modelo.obtener("T-101").estado);
                assertEquals(1, modelo.cambiosRecibidos());
                assertEquals(1, modelo.ultimasAlertas().size());
                assertTrue(latencias.copia().get(0).latenciaMs() >= 0);

                c.cerrar();
                assertEquals(0, servidor.cantidadSuscriptores());
            }
        }
    }

    @Test
    void laSondaSuscribeVariosOperadoresYCuentaFotosYCambios(@TempDir Path carpeta) throws Exception {
        try (ServidorFalso servidor = new ServidorFalso("tcp -h 127.0.0.1 -p 0")) {
            Properties p = propiedadesCliente(servidor);
            p.setProperty("Sonda.Operadores", "2");            // operador01 (Zona A) y operador02 (Zona B)
            p.setProperty("Sonda.DuracionSeg", "2");
            p.setProperty("Sonda.IdCorrida", "prueba");
            p.setProperty("Sonda.CarpetaSalida", carpeta.toString());

            AtomicBoolean disparo = new AtomicBoolean(false);
            Thread disparador = new Thread(() -> {
                try {
                    long limite = System.currentTimeMillis() + 5000;
                    while (servidor.cantidadSuscriptores() < 2) {
                        if (System.currentTimeMillis() > limite) {
                            return;   // la sonda no llego a suscribir a los 2: la prueba lo reporta
                        }
                        Thread.sleep(20);
                    }
                    long ahora = System.currentTimeMillis();
                    servidor.disparar(ServidorFalso.estado("T-101", "MT-01", "Zona A", EstadoOperativo.Critico, "TAMPER", 2000, ahora));
                    servidor.disparar(ServidorFalso.estado("T-201", "MT-02", "Zona B", EstadoOperativo.SinServicio, "LAST_GASP", 2000, ahora));
                    disparo.set(true);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            disparador.setDaemon(true);
            disparador.start();
            SondaLatencia.Resultado r = SondaLatencia.ejecutar(p);
            disparador.join(5000);
            assertTrue(disparo.get(), "el disparador no llego a disparar: la sonda no suscribio a los 2 operadores a tiempo");

            assertEquals(2, r.notificaciones());
            assertEquals(0, r.zonaNoAsignada());
            assertEquals(1, r.porOperador().get("operador01"));
            assertEquals(1, r.porOperador().get("operador02"));
            assertTrue(r.textoResumen().contains("Observadores suscritos: 2"), r.textoResumen());
            assertTrue(r.textoResumen().contains("fotos=1"), r.textoResumen());
            assertTrue(r.textoResumen().contains("cambios_recibidos=1"), r.textoResumen());
            assertTrue(r.csv().toFile().exists());
        }
    }
}
