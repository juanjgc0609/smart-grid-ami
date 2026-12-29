package ami.dist.registro;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import com.zeroc.Ice.Util;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;

@Timeout(10)
class RegistroCasosTest {

    // Localizar un tipo sin instancias falla con un motivo legible y queda contado:
    // el cliente sabe por que no hay servicio y las metricas reflejan la indisponibilidad.
    @Test
    void inexistenteDevuelveMotivoYCuentaFallo() {
        var registro = new RegistroServiciosI(0, () -> 0);

        var error = assertThrows(ServicioNoDisponible.class, () -> registro.localizar("ausente", null));

        assertEquals("sin instancias de ausente", error.razon);
        assertEquals(1, registro.localizaciones());
        assertEquals(1, registro.noDisponibles());
        assertEquals(0, registro.localizarTodos("ausente", null).length);
    }

    // Registrar dos veces la misma instancia reemplaza su proxy y no crea una segunda entrada:
    // si un servicio se reinicia en otro puerto, el registro no debe repartir carga a un fantasma.
    @Test
    void nuevaAltaSustituyeProxySinDuplicarInstancia() throws Exception {
        try (var comunicador = Util.initialize()) {
            var registro = new RegistroServiciosI(0, () -> 0);
            var proxyViejo = comunicador.stringToProxy("uno:tcp -p 1");
            var proxyNuevo = comunicador.stringToProxy("dos:tcp -p 1");

            registro.registrar("tipo", "id", proxyViejo, null);
            registro.registrar("tipo", "id", proxyNuevo, null);

            assertEquals(1, registro.registrados());
            assertEquals(proxyNuevo, registro.localizar("tipo", null));
        }
    }

    // Retirar es idempotente (repetir o retirar algo inexistente no falla) y una instancia
    // solo se retira de su tipo: un cierre repetido no debe tumbar servicios de otro tipo.
    @Test
    void retirarEsIdempotenteYAislaTipos() throws Exception {
        try (var comunicador = Util.initialize()) {
            var registro = new RegistroServiciosI(0, () -> 0);
            var proxy = comunicador.stringToProxy("uno:tcp -p 1");
            registro.registrar("a", "id", proxy, null);
            registro.registrar("b", "id", proxy, null);

            registro.retirar("a", "id", null);
            registro.retirar("a", "id", null);
            registro.retirar("ausente", "id", null);

            assertEquals(proxy, registro.localizar("b", null));
            assertEquals(1, registro.registrados());
            assertThrows(ServicioNoDisponible.class, () -> registro.localizar("a", null));
        }
    }

    // Con reloj simulado: la instancia que renueva su latido sobrevive a la purga y la que no,
    // se elimina justo al cumplirse el limite. Asi se detectan servicios caidos sin avisar.
    @Test
    void latidoConservaSoloLaInstanciaRenovadaEnElLimite() {
        var reloj = new AtomicLong();
        var registro = new RegistroServiciosI(100, reloj::get);
        try (var comunicador = Util.initialize()) {
            var proxy = comunicador.stringToProxy("uno:tcp -p 1");
            registro.registrar("t", "1", proxy, null);
            registro.registrar("t", "2", proxy, null);

            reloj.set(50);
            registro.registrar("t", "2", proxy, null);
            reloj.set(100);
            registro.purgar();

            assertEquals(1, registro.registrados());
            assertEquals(1, registro.purgados());

            reloj.set(150);
            registro.purgar();
            registro.purgar();

            assertEquals(0, registro.registrados());
            assertEquals(2, registro.purgados());
        }
    }

    // Altas simultaneas desde varios hilos no se pierden y el reparto por turnos recorre
    // todas las instancias: el estado compartido del registro esta bien protegido.
    @Test
    void altasConcurrentesNoSePierdenYConservanLosTurnos() throws Exception {
        final int instancias = 24;
        try (var comunicador = Util.initialize()) {
            var registro = new RegistroServiciosI(0, () -> 0);
            var salida = new CountDownLatch(1);
            var hilos = Executors.newFixedThreadPool(4);
            try {
                var tareas = new java.util.ArrayList<Future<?>>();
                for (int i = 0; i < instancias; i++) {
                    final int id = i;
                    var proxy = comunicador.stringToProxy("i" + i + ":tcp -p 1");
                    tareas.add(hilos.submit(() -> {
                        salida.await();
                        registro.registrar("t", "" + id, proxy, null);
                        return null;
                    }));
                }
                salida.countDown();
                for (var tarea : tareas) {
                    tarea.get(2, TimeUnit.SECONDS);
                }

                assertEquals(instancias, registro.registrados());

                var proxiesVistos = new java.util.HashSet<com.zeroc.Ice.ObjectPrx>();
                for (int i = 0; i < instancias; i++) {
                    proxiesVistos.add(registro.localizar("t", null));
                }
                assertEquals(instancias, proxiesVistos.size());
            } finally {
                salida.countDown();
                hilos.shutdownNow();
            }
        }
    }
}
