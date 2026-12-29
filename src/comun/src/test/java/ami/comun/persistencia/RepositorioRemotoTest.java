package ami.comun.persistencia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.RegistroServiciosPrx;
import SmartGrid.RepositorioDatosRedPrx;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.SenalCritica;
import ami.comun.ice.IceDePrueba;
import ami.comun.ice.Localizador;
import ami.comun.ice.RegistroFalso;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** RepositorioRemoto contra un RepositorioDatosRedI real (sobre RepositorioMemoria) por ICE en 127.0.0.1. */
@Timeout(60)
class RepositorioRemotoTest {

    private Communicator comServidor;
    private Communicator comRegistro;
    private Communicator comCliente;
    private RepositorioMemoria memoria;
    private RepositorioRemoto remoto;

    @BeforeEach
    void preparar() {
        comServidor = IceDePrueba.nuevo();
        comRegistro = IceDePrueba.nuevo();
        comCliente = IceDePrueba.nuevo();
        memoria = new RepositorioMemoria();
        RegistroFalso registro = new RegistroFalso();
        registro.poner("RepositorioDatosRed", IceDePrueba.adaptador(comServidor, "Repo")
                .add(new RepositorioDatosRedI(memoria), Util.stringToIdentity("RepositorioDatosRed")));
        String registroComoTexto = comRegistro.proxyToString(IceDePrueba.adaptador(comRegistro, "Reg")
                .add(registro, Util.stringToIdentity("RegistroServicios")));
        RegistroServiciosPrx registroPrx = RegistroServiciosPrx.uncheckedCast(comCliente.stringToProxy(registroComoTexto));
        remoto = new RepositorioRemoto(new Localizador<>(registroPrx, "RepositorioDatosRed",
                RepositorioDatosRedPrx::uncheckedCast, 30, 2000));
    }

    @AfterEach
    void limpiar() {
        comCliente.destroy();
        comRegistro.destroy();
        comServidor.destroy();
    }

    private static Lectura lectura(String meter) {
        return new Lectura(meter, "T-1", 1L, 120.0, 1.0, 10.0, "NORMAL", 2L);
    }

    @Test
    void lasLlamadasLlegaranAlRepositorioReal() throws Exception {
        remoto.guardarLecturas("c1", new Lectura[] {lectura("M1"), lectura("M2"), lectura("M3")});
        assertEquals(3, memoria.lecturasGuardadas());
    }

    @Test
    void bandejaEventosCriticosYResultadoViajanPorICE() throws Exception {
        SenalCritica s = new SenalCritica("c1-M1-1", "M1", 1L, lectura("M1"));
        assertEquals(1, remoto.registrarEnBandeja("c1", new SenalCritica[] {s}).length);
        assertEquals(1, remoto.pendientesBandeja(10).length);
        EventoRed ev = new EventoRed("M1", "T-1", 1L, "NORMAL", "X", 1, "c1-M1-1", 2L);
        assertEquals(1, remoto.guardarEventosCriticos("c1", new EventoRed[] {ev}, new String[] {"c1-M1-1"}));
        assertEquals(0, remoto.guardarEventosCriticos("c1", new EventoRed[] {ev}, new String[] {"c1-M1-1"}));

        ResultadoAnalitica r = new ResultadoAnalitica();
        r.idCorrida = "k1";
        BalanceTransformador b = new BalanceTransformador();
        b.transformerId = "T-1";
        b.mes = 3;
        r.porTransformador = new BalanceTransformador[] {b};
        remoto.guardarResultado(r, 1735689600000L);
        assertEquals(1, remoto.consultarBalance("k1", 3).length);
        assertEquals(0, remoto.consultarBalance("k1", 4).length);
    }

    @Test
    void laExcepcionDeSliceDelRepositorioPasaTalCual() {
        assertThrows(AccesoDenegado.class, () -> remoto.buscarUsuario("nadie"));
    }

    @Test
    void conElRepositorioCaidoLanzaErrorAmiRepositorioNoDisponible() {
        comServidor.destroy();
        ErrorAmi e = assertThrows(ErrorAmi.class, () -> remoto.guardarLecturas("c1", new Lectura[] {lectura("M1")}));
        assertEquals("repositorio no disponible", e.razon);
    }

    @Test
    void cargarTopologiaNoExisteADistancia() {
        assertThrows(UnsupportedOperationException.class, () -> remoto.cargarTopologia(null));
    }
}
