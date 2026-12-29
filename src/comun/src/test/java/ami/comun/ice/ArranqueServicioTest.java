package ami.comun.ice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ami.comun.persistencia.RepositorioDatosRedI;
import ami.comun.persistencia.RepositorioMemoria;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(90)
class ArranqueServicioTest {

    @TempDir
    Path carpeta;

    private Communicator comRegistro;
    private RegistroFalso registro;
    private String registroComoTexto;

    @BeforeEach
    void preparar() {
        comRegistro = IceDePrueba.nuevo();
        registro = new RegistroFalso();
        registroComoTexto = comRegistro.proxyToString(IceDePrueba.adaptador(comRegistro, "Reg")
                .add(registro, Util.stringToIdentity("RegistroServicios")));
    }

    @AfterEach
    void limpiar() {
        comRegistro.destroy();
    }

    private Properties props(boolean conRegistro) {
        Properties p = IceDePrueba.propiedades();
        p.setProperty("Prueba.Endpoints", "tcp -h 127.0.0.1 -p 0");
        p.setProperty("Ami.ResultadosCarpeta", carpeta.toString());
        p.setProperty("Ami.ResumenSeg", "1");
        p.setProperty("Ami.LatidoSeg", "1");
        if (conRegistro) {
            p.setProperty("Registro.Proxy", registroComoTexto);
        }
        return p;
    }

    @Test
    void carpetaMetricasInvalidaTambienLimpia() throws Exception {
        Path archivo=carpeta.resolve("no-es-directorio");
        Files.writeString(archivo,"ocupado");
        var p=props(false);
        p.setProperty("Ami.ResultadosCarpeta",archivo.toString());
        try (var servicio=new ArranqueServicio("prueba","Prueba",p)) {
            assertThrows(IllegalStateException.class,servicio::activar);
            assertTrue(servicio.estaApagado());
        }
    }

    @Test
    void activarFallidoDestruyeElCommunicator() {
        var p = props(false);
        p.setProperty("Registro.Proxy", "registro:protocoloInexistente");
        try (var servicio = new ArranqueServicio("prueba", "Prueba", p)) {
            servicio.agregar(new RepositorioDatosRedI(new RepositorioMemoria()), "RepositorioDatosRed");
            servicio.anunciar("RepositorioDatosRed", "RepositorioDatosRed");
            assertThrows(RuntimeException.class, servicio::activar);
            assertTrue(servicio.estaApagado());
            assertTrue(servicio.communicator().isShutdown());
        }
    }

    @Test
    void faltandoElEndpointFallaConMensajeClaro() {
        Properties p = IceDePrueba.propiedades();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new ArranqueServicio("prueba", "Prueba", p));
        assertTrue(e.getMessage().contains("Prueba.Endpoints"));
    }

    @Test
    void anunciaConLatidoYAlApagarRetiraEscribeLaFilaFinalYDestruyeEnEseOrden() throws Exception {
        Properties p = props(true);
        p.setProperty("Ami.ResumenSeg", "3600");              // sin filas periodicas: solo la cabecera y la final
        ArranqueServicio s = new ArranqueServicio("prueba", "Prueba", p);
        s.agregar(new RepositorioDatosRedI(new RepositorioMemoria()), "RepositorioDatosRed");
        s.anunciar("RepositorioDatosRed.Interno", "RepositorioDatosRed");
        // columna "orden": en la fila final debe valer 1 = ya se retiro del registro y el communicator ya se destruyo
        s.metrica("orden", () -> (!registro.retirados.isEmpty() && s.communicator().isShutdown()) ? 1 : 0);
        AtomicInteger ganchos = new AtomicInteger();
        s.alApagar(ganchos::incrementAndGet);
        s.activar();

        assertTrue(IceDePrueba.esperar(() -> registro.registros.get() >= 2, 20_000), "no hubo anuncio y latido");
        assertNotNull(registro.registrado("RepositorioDatosRed.Interno"));
        assertTrue(s.idInstancia().startsWith("Prueba-127.0.0.1-"), s.idInstancia());

        // dos llamadores a la vez: los dos vuelven solo cuando el apagado termino
        AtomicInteger apagadosAlVolver = new AtomicInteger();
        Runnable apagar = () -> {
            s.apagar();
            if (s.communicator().isShutdown() && !registro.retirados.isEmpty()) {
                apagadosAlVolver.incrementAndGet();
            }
        };
        Thread a = new Thread(apagar);
        Thread b = new Thread(apagar);
        a.start();
        b.start();
        a.join();
        b.join();
        assertEquals(2, apagadosAlVolver.get());
        assertEquals(1, registro.retirados.size(), "retirar se hace una sola vez");
        assertEquals("RepositorioDatosRed.Interno/" + s.idInstancia(), registro.retirados.get(0));
        assertEquals(1, ganchos.get());

        Path csv;
        try (Stream<Path> archivos = Files.list(carpeta)) {
            csv = archivos.filter(f -> f.getFileName().toString().startsWith("prueba-")).findFirst().orElseThrow();
        }
        List<String> filas = Files.readAllLines(csv, StandardCharsets.UTF_8);
        assertEquals("marcaTiempoMs,iso,orden", filas.get(0));
        List<String> conUno = filas.stream().skip(1).filter(f -> f.endsWith(",1")).collect(Collectors.toList());
        assertEquals(1, conUno.size(), "exactamente una fila final: " + filas);
        assertTrue(filas.get(filas.size() - 1).endsWith(",1"), "la fila final es la ultima");
    }

    @Test
    void sinRegistroProxyNoAnunciaNadaYApagaBien() throws Exception {
        ArranqueServicio s = new ArranqueServicio("prueba", "Prueba", props(false));
        s.agregar(new RepositorioDatosRedI(new RepositorioMemoria()), "RepositorioDatosRed");
        s.anunciar("RepositorioDatosRed", "RepositorioDatosRed");
        s.activar();
        s.apagar();
        s.apagar();                                           // repetir es inofensivo
        assertTrue(s.estaApagado());
        assertEquals(0, registro.registros.get());
        assertThrows(IllegalStateException.class, () -> s.metrica("tarde", () -> 0));
    }

    @Test
    void conRegistroCaidoElAnuncioReintentaSinFallarYApagaBien() throws Exception {
        Properties p = props(true);
        comRegistro.destroy();                                // el registro no esta
        ArranqueServicio s = new ArranqueServicio("prueba", "Prueba", p);
        s.agregar(new RepositorioDatosRedI(new RepositorioMemoria()), "RepositorioDatosRed");
        s.anunciar("RepositorioDatosRed.Interno", "RepositorioDatosRed");
        s.activar();                                          // no lanza
        s.apagar();                                           // tampoco: el retiro falla en silencio
        assertTrue(s.estaApagado());
    }

    @Test
    void hostYPuertoUsaElHostDelEndpointOElNombreDeLaMaquina() {
        assertEquals("10.0.0.5-4000", ArranqueServicio.calcularHostYPuerto("10.0.0.5", 4000));
        String sinHost = ArranqueServicio.calcularHostYPuerto("", 4000);
        assertTrue(sinHost.endsWith("-4000"));
        assertTrue(sinHost.length() > "-4000".length());          // lleva un nombre de host, no vacio
        assertEquals(sinHost, ArranqueServicio.calcularHostYPuerto(null, 4000));
    }
}
