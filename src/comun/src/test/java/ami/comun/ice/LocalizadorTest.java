package ami.comun.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.RegistroServiciosPrx;
import SmartGrid.RepositorioDatosRedPrx;
import SmartGrid.ServicioNoDisponible;
import ami.comun.persistencia.RepositorioDatosRedI;
import ami.comun.persistencia.RepositorioMemoria;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ConnectionRefusedException;
import com.zeroc.Ice.LocalException;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Util;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class LocalizadorTest {

    private static final String TIPO = "RepositorioDatosRed";

    private Communicator comRegistro;
    private Communicator comServicio;
    private Communicator comCliente;
    private RegistroFalso registro;
    private RegistroServiciosPrx registroPrx;
    private final AtomicLong reloj = new AtomicLong(1_000_000);

    @BeforeEach
    void preparar() {
        comRegistro = IceDePrueba.nuevo();
        comServicio = IceDePrueba.nuevo();
        comCliente = IceDePrueba.nuevo();
        registro = new RegistroFalso();
        ObjectAdapter ar = IceDePrueba.adaptador(comRegistro, "Reg");
        registroPrx = RegistroServiciosPrx.uncheckedCast(ar.add(registro, Util.stringToIdentity("RegistroServicios")));
        ObjectAdapter as = IceDePrueba.adaptador(comServicio, "Srv");
        ObjectPrx servicio = as.add(new RepositorioDatosRedI(new RepositorioMemoria()),
                Util.stringToIdentity("RepositorioDatosRed"));
        registro.poner(TIPO, servicio);
        // el cliente usa su propio communicator: el proxy del registro viaja como cadena
        registroPrx = RegistroServiciosPrx.uncheckedCast(comCliente.stringToProxy(comRegistro.proxyToString(registroPrx)));
    }

    @AfterEach
    void limpiar() {
        comCliente.destroy();
        comServicio.destroy();
        comRegistro.destroy();
    }

    private Localizador<RepositorioDatosRedPrx> nuevoLocalizador() {
        return new Localizador<>(registroPrx, TIPO, RepositorioDatosRedPrx::uncheckedCast, 30, 2000, reloj::get);
    }

    @Test
    void sinReintentoEjecutaUnaVezYRelocalizaEnLaSiguienteLlamada() throws Exception {
        for (boolean largo : new boolean[]{false, true}) {
            var loc = nuevoLocalizador();
            var intentos = new AtomicInteger();
            Localizador.Llamada<RepositorioDatosRedPrx, Void> falla = p -> {
                intentos.incrementAndGet();
                throw new com.zeroc.Ice.ConnectionLostException();
            };
            assertThrows(com.zeroc.Ice.ConnectionLostException.class, () -> {
                if (largo) loc.invocarSinTimeoutSinReintento(falla);
                else loc.invocarSinReintento(falla);
            });
            assertEquals(1, intentos.get());
            long antes = loc.relocalizaciones();
            assertNotNull(loc.invocarSinReintento(RepositorioDatosRedPrx::obtenerTopologia));
            assertEquals(antes + 1, loc.relocalizaciones());
        }
    }

    @Test
    void registroLentoNoBloqueaElUsoDelCache() throws Exception {
        var entro = new java.util.concurrent.CountDownLatch(1);
        var liberar = new java.util.concurrent.CountDownLatch(1);
        var veces = new AtomicInteger();
        ObjectPrx servicio = registro.registrado(TIPO);
        RegistroFalso lento = new RegistroFalso() {
            @Override public ObjectPrx localizar(String tipo, com.zeroc.Ice.Current c) {
                if (veces.incrementAndGet() > 1) {
                    entro.countDown();
                    try { if (!liberar.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("registro bloqueado"); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
                }
                return servicio;
            }
        };
        var ar = IceDePrueba.adaptador(comRegistro, "Lento");
        var prx = ar.add(lento, Util.stringToIdentity("Lento"));
        var cliente = RegistroServiciosPrx.uncheckedCast(comCliente.stringToProxy(prx.toString()));
        var loc = new Localizador<>(cliente,TIPO,RepositorioDatosRedPrx::uncheckedCast,30,4000,reloj::get);
        var primero = loc.proxy();
        reloj.addAndGet(31_000);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var refresco = pool.submit(loc::proxy);
            org.junit.jupiter.api.Assertions.assertTrue(entro.await(2,java.util.concurrent.TimeUnit.SECONDS));
            assertSame(primero, pool.submit(loc::proxy).get(1,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2,veces.get());
            liberar.countDown();
            assertNotNull(refresco.get(2,java.util.concurrent.TimeUnit.SECONDS));
        } finally { liberar.countDown(); pool.shutdownNow(); }
    }

    @Test
    void guardaElProxyYRelocalizaCadaIntervalo() throws Exception {
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        loc.proxy();
        loc.proxy();
        assertEquals(1, registro.localizaciones.get());       // el segundo uso sale del cache
        reloj.addAndGet(29_000);
        loc.proxy();
        assertEquals(1, registro.localizaciones.get());       // aun no vence Ami.RelocalizarSeg
        reloj.addAndGet(2_000);
        loc.proxy();
        assertEquals(2, registro.localizaciones.get());       // ya vencio: pregunta de nuevo
    }

    @Test
    void invocarLlamaDeVerdadAlServicio() throws Exception {
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        assertNotNull(loc.invocar(RepositorioDatosRedPrx::obtenerTopologia));
        assertNotNull(loc.invocarSinTimeout(RepositorioDatosRedPrx::obtenerTopologia));
    }

    @Test
    void ante_LocalException_relocalizaYReintentaUnaVez() throws Exception {
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        AtomicInteger intentos = new AtomicInteger();
        String r = loc.invocar(p -> {
            if (intentos.getAndIncrement() == 0) {
                throw new ConnectionRefusedException();
            }
            return "ok";
        });
        assertEquals("ok", r);
        assertEquals(2, intentos.get());
        assertEquals(2, registro.localizaciones.get());       // la falla provoco una relocalizacion
    }

    @Test
    void siElSegundoIntentoTambienFallaLaExcepcionSale() {
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        AtomicInteger intentos = new AtomicInteger();
        assertThrows(LocalException.class, () -> loc.invocar(p -> {
            intentos.incrementAndGet();
            throw new ConnectionRefusedException();
        }));
        assertEquals(2, intentos.get());                      // un intento y un reintento, no mas
    }

    @Test
    void tipoSinInstanciasLanzaServicioNoDisponible() {
        Localizador<RepositorioDatosRedPrx> loc = new Localizador<>(registroPrx, "NoExiste",
                RepositorioDatosRedPrx::uncheckedCast, 30, 2000, reloj::get);
        assertThrows(ServicioNoDisponible.class, loc::proxy);
    }

    @Test
    void siElRegistroCaeSeSigueConElProxyGuardado() throws Exception {
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        RepositorioDatosRedPrx antes = loc.proxy();
        comRegistro.destroy();                                // el registro desaparece
        reloj.addAndGet(60_000);                              // toca relocalizar
        RepositorioDatosRedPrx despues = loc.proxy();         // no lanza: conserva el anterior
        assertSame(antes, despues);
        assertNotNull(loc.invocar(RepositorioDatosRedPrx::obtenerTopologia));   // y el servicio sigue respondiendo
    }

    @Test
    void sinRegistroNiProxyGuardadoLanzaServicioNoDisponible() {
        comRegistro.destroy();
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        assertThrows(ServicioNoDisponible.class, loc::proxy);
    }

    @Test
    void todosDevuelveLasInstanciasRegistradas() throws Exception {
        Localizador<RepositorioDatosRedPrx> loc = nuevoLocalizador();
        assertEquals(1, loc.todos().size());
    }
}
