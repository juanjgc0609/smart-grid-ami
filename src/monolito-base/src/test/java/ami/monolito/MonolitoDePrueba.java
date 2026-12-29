package ami.monolito;

import SmartGrid.ConsultaExternaPrx;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.GestorSesionPrx;
import SmartGrid.IngestaPrx;
import SmartGrid.ServicioAnaliticaPrx;
import SmartGrid.ServicioEstadoRedPrx;
import SmartGrid.Sesion;
import ami.comun.analitica.MetodoEnergia;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dataset.ArchivosDataset;
import ami.comun.dataset.ConstructorIndice;
import ami.comun.dominio.MapaTopologia;
import ami.comun.muestra.GeneradorMuestra;
import ami.comun.persistencia.RepositorioDatos;
import ami.comun.persistencia.RepositorioMemoria;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;

/**
 * Fixture de las pruebas: genera una muestra sintetica pequena, levanta el monolito en un puerto libre
 * con RepositorioMemoria y ofrece proxies desde OTRO communicator (la llamada pasa por TCP de verdad).
 */
final class MonolitoDePrueba implements AutoCloseable {

    final GeneradorMuestra.Resultado muestra;
    final Path carpetaIndice;
    final MapaTopologia mapa;
    final RepositorioMemoria repositorio = new RepositorioMemoria();
    final ServidorMonolito servidor;
    final Communicator cliente;

    MonolitoDePrueba(Path tmp) throws Exception {
        this(tmp, 2000, false);
    }

    /**
     * @param timeoutObservadorMs Ami.TimeoutObservadorMs del monolito
     * @param fallarGuardarEstados si es true, el repositorio que ve el monolito lanza ErrorAmi en guardarEstados
     */
    MonolitoDePrueba(Path tmp, int timeoutObservadorMs, boolean fallarGuardarEstados) throws Exception {
        this(tmp, timeoutObservadorMs, fallarGuardarEstados ? "guardarEstados" : null);
    }

    /** @param metodoQueFalla nombre del metodo del repositorio que lanza ErrorAmi (null = ninguno) */
    MonolitoDePrueba(Path tmp, int timeoutObservadorMs, String metodoQueFalla) throws Exception {
        cliente = Util.initialize();
        try {
            GeneradorMuestra.Parametros p = new GeneradorMuestra.Parametros();
            p.metodoEnergia = MetodoEnergia.ULTIMA_MENOS_PRIMERA;
            muestra = GeneradorMuestra.generar(tmp.resolve("datos"), p);
            carpetaIndice = tmp.resolve("indice");
            new ConstructorIndice(muestra.carpeta.resolve(ArchivosDataset.TELEMETRIA), carpetaIndice).construir();

            SmartGrid.Topologia t = LectorTopologiaCsv.leer(muestra.carpeta);
            mapa = new MapaTopologia(t);
            repositorio.cargarTopologia(t);
            repositorio.sembrarUsuariosDemo(mapa.zonas());

            Properties props = Util.createProperties();
            props.setProperty("Monolito.Endpoints", "tcp -h 127.0.0.1 -p 0");       // puerto libre
            props.setProperty("Ice.MessageSizeMax", "4096");
            props.setProperty("Ice.ThreadPool.Server.Size", "4");
            props.setProperty("Ami.Dataset", muestra.carpeta.toString());
            props.setProperty("Ami.Indice", carpetaIndice.toString());
            props.setProperty("Ami.MetodoEnergia", "ULTIMA_MENOS_PRIMERA");
            props.setProperty("Ami.TimeoutObservadorMs", String.valueOf(timeoutObservadorMs));
            servidor = new ServidorMonolito(props, metodoQueFalla != null ? conFalloEn(metodoQueFalla) : repositorio);
        } catch (Exception | Error e) {
            cliente.destroy();                       // si el constructor falla, no queda el communicator abierto
            throw e;
        }
    }

    /** El mismo repositorio en memoria, pero ese metodo lanza ErrorAmi (simula una base que falla). */
    private RepositorioDatos conFalloEn(String nombreMetodo) {
        return (RepositorioDatos) Proxy.newProxyInstance(RepositorioDatos.class.getClassLoader(),
                new Class<?>[] {RepositorioDatos.class}, (proxy, metodo, args) -> {
                    if (metodo.getName().equals(nombreMetodo)) {
                        throw new ErrorAmi("fallo simulado de la base en " + nombreMetodo);
                    }
                    try {
                        return metodo.invoke(repositorio, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private ObjectPrx remoto(String identidad) {
        return cliente.stringToProxy(servidor.proxy(identidad).toString());
    }

    IngestaPrx ingesta() {
        return IngestaPrx.uncheckedCast(remoto("Ingesta"));
    }

    GestorSesionPrx sesiones() {
        return GestorSesionPrx.uncheckedCast(remoto("GestorSesion"));
    }

    ServicioEstadoRedPrx estadoRed() {
        return ServicioEstadoRedPrx.uncheckedCast(remoto("ServicioEstadoRed"));
    }

    ConsultaExternaPrx consultaExterna() {
        return ConsultaExternaPrx.uncheckedCast(remoto("ConsultaExterna"));
    }

    ServicioAnaliticaPrx analitica() {
        return ServicioAnaliticaPrx.uncheckedCast(remoto("ServicioAnalitica"));
    }

    /** Inicia sesion con usuario = clave (usuarios de demostracion) y devuelve la credencial. */
    Credencial credencial(String usuario) throws Exception {
        Sesion s = sesiones().iniciarSesion(usuario, usuario);
        return new Credencial(s.token, new String[0]);
    }

    @Override
    public void close() {
        cliente.destroy();
        servidor.close();
    }
}
