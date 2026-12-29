package ami.cliente;

import SmartGrid.ErrorAmi;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ResultadoAnalitica;
import ami.cliente.red.ConexionServicios;
import ami.cliente.red.ConfiguracionCliente;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

// Lanzador por linea de comandos de la analitica anual (demo y experimentos de escalabilidad). Sin interfaz:
// inicia sesion, llama ejecutarBalanceAnual SIN timeout de invocacion, mide el tiempo de pared y cierra sesion.
// Sirve contra la distribuida (via acceso, Cliente.Modo=registro) y contra el monolito (Cliente.Modo=directo):
// solo cambia el .cfg. Reutiliza ConexionServicios, asi que localiza los servicios igual que el cliente del operador.
// Uso: LanzadorAnalitica [ruta.cfg] [--Lanzador.Trabajadores=4 ...]   (clave: variable AMI_CLAVE o Lanzador.Clave)
public class LanzadorAnalitica {

    // Parametros leidos del .cfg (propiedades Lanzador.*).
    public record Configuracion(String usuario, String clave, int mesDesde, int mesHasta, String[] transformadores,
                                int trabajadores, String etiqueta, boolean escribirCsv, Path carpeta) {

        public static Configuracion desde(Properties p, Function<String, String> entorno) {
            String usuario = p.getProperty("Lanzador.Usuario");
            if (usuario.isEmpty()) {
                throw new IllegalArgumentException("Falta Lanzador.Usuario");
            }
            String clave = entorno.apply("AMI_CLAVE");
            if (clave == null || clave.isEmpty()) {
                clave = p.getProperty("Lanzador.Clave");
            }
            if (clave.isEmpty()) {
                throw new IllegalArgumentException("Falta la clave: variable de entorno AMI_CLAVE o Lanzador.Clave");
            }
            int desde = p.getPropertyAsIntWithDefault("Lanzador.MesDesde", 1);
            int hasta = p.getPropertyAsIntWithDefault("Lanzador.MesHasta", 12);
            if (desde < 1 || hasta > 12 || desde > hasta) {
                throw new IllegalArgumentException("Meses invalidos: " + desde + ".." + hasta);
            }
            int trabajadores = p.getPropertyAsIntWithDefault("Lanzador.Trabajadores", 1);
            if (trabajadores < 1) {
                throw new IllegalArgumentException("Lanzador.Trabajadores debe ser >= 1");
            }
            // vacio = todos los transformadores
            String lista = p.getProperty("Lanzador.Transformadores").trim();
            String[] ids = lista.isEmpty() ? new String[0] : Arrays.stream(lista.split(",")).map(String::trim)
                    .filter(s -> !s.isEmpty()).toArray(String[]::new);
            return new Configuracion(usuario, clave, desde, hasta, ids, trabajadores,
                    p.getPropertyWithDefault("Lanzador.Etiqueta", ""),
                    p.getPropertyAsIntWithDefault("Lanzador.EscribirCsv", 1) != 0,
                    Paths.get(p.getPropertyWithDefault("Ami.ResultadosCarpeta", "resultados")));
        }
    }

    // Lo medido en una corrida; paredMs se mide aqui (cliente), duracionMs es el que reporta el servicio.
    public record Resumen(long paredMs, ResultadoAnalitica resultado, int filasTransformador, int transformadoresDistintos) {

        public String texto() {
            ResultadoAnalitica r = resultado;
            return "Corrida " + r.idCorrida + " (" + r.implementacion + ")\n"
                    + "  duracion de pared (cliente): " + paredMs + " ms\n"
                    + "  duracion reportada por el servicio: " + r.duracionMs + " ms\n"
                    + "  trabajadores: " + r.trabajadores + "\n"
                    + "  transformadores: " + transformadoresDistintos + " (filas de balance por transformador/mes: "
                    + filasTransformador + ")\n"
                    + "  filas de balance por circuito/mes: " + r.porCircuito.length + "\n"
                    + "  tareas reasignadas: " + r.tareasReasignadas + "\n"
                    + "  filas sin cuadrar: " + r.filasSinCuadrar + "\n"
                    + "  transformadores criticos: " + r.transformadoresCriticos.length + "\n"
                    + "  cpu total (ms): " + r.cpuMsTotal + ", memoria pico (MB): " + r.memPicoMb;
        }
    }

    public static void main(String[] args) {
        try {
            Properties props = ConfiguracionCliente.cargar(args, "config/lanzador-analitica.cfg");
            Configuracion cfg = Configuracion.desde(props, System::getenv);
            Resumen resumen = ejecutar(props, cfg);
            System.out.println(resumen.texto());
            if (cfg.escribirCsv()) {
                System.out.println("CSV: " + escribirCsv(cfg, resumen));
            }
        } catch (IllegalArgumentException | ErrorAmi | IOException | CompletionException e) {
            Throwable causa = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            String razon = causa instanceof ErrorAmi ea ? ea.razon : causa.getMessage();
            System.err.println("Error: " + causa.getClass().getSimpleName() + " " + razon);
            System.exit(1);
        }
    }

    public static Resumen ejecutar(Properties props, Configuracion cfg) throws ErrorAmi {
        InitializationData datos = new InitializationData();
        datos.properties = props;   // sin Ice.Override.Timeout: la analitica anual puede tardar minutos
        try (Communicator com = Util.initialize(datos)) {
            // Sin adaptador de callbacks ni modelo: aqui solo se usan sesion y analitica.
            ConexionServicios servicios = new ConexionServicios(com, null, null, null);
            servicios.iniciarSesion(cfg.usuario(), cfg.clave());
            try {
                ParametrosAnalitica p = new ParametrosAnalitica(cfg.mesDesde(), cfg.mesHasta(),
                        cfg.transformadores(), cfg.trabajadores());
                long inicio = System.nanoTime();
                ResultadoAnalitica r = servicios.ejecutarBalanceAnual(p).join();
                long paredMs = (System.nanoTime() - inicio) / 1_000_000;
                Set<String> ids = new HashSet<>();
                Arrays.stream(r.porTransformador).forEach(b -> ids.add(b.transformerId));
                return new Resumen(paredMs, r, r.porTransformador.length, ids.size());
            } finally {
                servicios.cerrar();
            }
        }
    }

    // Una fila por corrida en <carpeta>/lanzador_analitica.csv (se agrega; cabecera solo si el archivo es nuevo).
    public static Path escribirCsv(Configuracion cfg, Resumen s) throws IOException {
        Files.createDirectories(cfg.carpeta());
        Path csv = cfg.carpeta().resolve("lanzador_analitica.csv");
        ResultadoAnalitica r = s.resultado();
        StringBuilder sb = new StringBuilder();
        if (!Files.exists(csv)) {
            sb.append("fecha,etiqueta,idCorrida,implementacion,trabajadores,mesDesde,mesHasta,paredMs,duracionServicioMs,"
                    + "transformadores,filasTransformador,filasCircuito,tareasReasignadas,filasSinCuadrar,cpuMsTotal,memPicoMb\n");
        }
        sb.append(Instant.now()).append(',').append(cfg.etiqueta().replace(',', ';')).append(',').append(r.idCorrida)
                .append(',').append(r.implementacion).append(',').append(r.trabajadores).append(',').append(cfg.mesDesde())
                .append(',').append(cfg.mesHasta()).append(',').append(s.paredMs()).append(',').append(r.duracionMs)
                .append(',').append(s.transformadoresDistintos()).append(',').append(s.filasTransformador())
                .append(',').append(r.porCircuito.length).append(',').append(r.tareasReasignadas)
                .append(',').append(r.filasSinCuadrar).append(',').append(r.cpuMsTotal).append(',').append(r.memPicoMb)
                .append('\n');
        Files.writeString(csv, sb.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return csv;
    }
}
