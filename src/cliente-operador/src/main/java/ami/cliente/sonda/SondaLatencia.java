package ami.cliente.sonda;

import SmartGrid.Sesion;
import ami.cliente.modelo.ModeloRed;
import ami.cliente.red.ConexionServicios;
import ami.cliente.red.ConfiguracionCliente;
import ami.cliente.red.RegistroLatencias;
import ami.cliente.red.VigilanteSuscripcion;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// Sonda sin interfaz para el experimento de los N operadores del COD (escenario de latencia de notificacion).
// Abre N sesiones en un mismo proceso y un mismo communicator; cada una con su propio observador y modelo.
// Propiedades Sonda.*: Operadores, DuracionSeg, IdCorrida, Prefijo, Clave (vacia = igual al usuario), CarpetaSalida.
// Uso: SondaLatencia [ruta.cfg] [--Sonda.Operadores=3 ...]
public class SondaLatencia {

    public record Resultado(Path csv, Path resumen, int notificaciones, int zonaNoAsignada,
                            Map<String, Integer> porOperador, String textoResumen) {
    }

    public static void main(String[] args) throws Exception {
        Properties props = ConfiguracionCliente.cargar(args, "config/sonda.cfg");
        Resultado r = ejecutar(props);
        System.out.println(r.textoResumen());
        System.out.println("CSV: " + r.csv());
    }

    // Observadores suscritos, sus zonas y lo que recibio cada uno: una foto inicial y N cambios por callback.
    // Los "cambios" son todos los que llegaron por callback. El servicio no notifica a un transformador ya en
    // Critico por eventos del mismo nivel o menores hasta que vence la ventana de normalizacion (tiempo de dataset).
    static String describirSuscripciones(Map<String, Set<String>> zonas, Map<String, ModeloRed> modelos) {
        StringBuilder sb = new StringBuilder();
        sb.append("Observadores suscritos: ").append(modelos.size()).append('\n');
        for (Map.Entry<String, ModeloRed> e : modelos.entrySet()) {
            ModeloRed m = e.getValue();
            sb.append(String.format("  %s zonas=%s fotos=%d (%d transformadores, %d ya criticos en la foto) cambios_recibidos=%d resuscripciones=%d%n",
                    e.getKey(), new TreeSet<>(zonas.get(e.getKey())),
                    m.fotosRecibidas(), m.estadosEnFotos(), m.criticosEnFotos(), m.cambiosRecibidos(), m.resuscripciones()));
        }
        for (ModeloRed m : modelos.values()) {
            if (m.criticosEnFotos() > 0) {
                sb.append("AVISO: hay transformadores ya criticos en la foto inicial (estado de una corrida anterior).\n")
                        .append("  Un transformador ya en Critico no notifica por eventos del mismo nivel o menores hasta que vence\n")
                        .append("  la ventana de normalizacion (Ami.VentanaNormalizacionMs, en tiempo de dataset).\n")
                        .append("  Para medir, reinicie el servidor entre corridas y arranque la sonda antes del simulador.\n");
                break;
            }
        }
        sb.append(avisoObservadoresSilenciosos(zonas, modelos));
        return sb.toString();
    }

    // Un observador con 0 cambios mientras otro de su MISMA zona recibio alguno: probablemente el servidor
    // lo retiro en silencio por timeout del callback. Solo informa; no altera la medida de latencia.
    static String avisoObservadoresSilenciosos(Map<String, Set<String>> zonas, Map<String, ModeloRed> modelos) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, ModeloRed> e : modelos.entrySet()) {
            if (e.getValue().cambiosRecibidos() > 0) {
                continue;
            }
            for (Map.Entry<String, ModeloRed> otro : modelos.entrySet()) {
                boolean mismaZona = !Collections.disjoint(zonas.get(e.getKey()), zonas.get(otro.getKey()));
                if (!otro.getKey().equals(e.getKey()) && mismaZona && otro.getValue().cambiosRecibidos() > 0) {
                    sb.append("AVISO: ").append(e.getKey()).append(" recibio 0 cambios pero ").append(otro.getKey())
                            .append(" (misma zona) recibio ").append(otro.getValue().cambiosRecibidos())
                            .append(": el servidor pudo retirarlo por timeout del callback.\n");
                    break;
                }
            }
        }
        return sb.toString();
    }

    private static void registrar(List<String> eventos, String operador, String texto) {
        String linea = "  " + System.currentTimeMillis() + " " + operador + " " + texto;
        eventos.add(linea);
        System.out.println("Sonda:" + linea);
    }

    public static Resultado ejecutar(Properties props) throws IOException, InterruptedException {
        int n = props.getPropertyAsIntWithDefault("Sonda.Operadores", 30);
        int duracionSeg = props.getPropertyAsIntWithDefault("Sonda.DuracionSeg", 60);
        String idCorrida = props.getPropertyWithDefault("Sonda.IdCorrida", "sonda");
        String prefijo = props.getPropertyWithDefault("Sonda.Prefijo", "operador");
        String claveFija = props.getProperty("Sonda.Clave");   // vacia = regla "clave = usuario" de la semilla
        Path carpeta = Path.of(props.getPropertyWithDefault("Sonda.CarpetaSalida", "resultados"));
        Files.createDirectories(carpeta);

        InitializationData datos = new InitializationData();
        datos.properties = props;
        RegistroLatencias latencias = new RegistroLatencias(5_000_000);
        Map<String, Set<String>> zonasPorOperador = new TreeMap<>();
        Map<String, ModeloRed> modelos = new TreeMap<>();   // para contar fotos y cambios al terminar
        List<ConexionServicios> conexiones = new ArrayList<>();
        List<VigilanteSuscripcion> vigilantes = new ArrayList<>();
        // Perdidas y re-suscripciones durante la medicion: quedan en el resumen (una re-suscripcion a mitad de la
        // medicion pudo hacer perder notificaciones; la foto nueva no cuenta como cambio).
        List<String> eventosReconexion = Collections.synchronizedList(new ArrayList<>());
        int vigilanciaSeg = props.getPropertyAsIntWithDefault("Cliente.VigilanciaSeg", 0);
        String textoSuscripcion;

        try (Communicator com = Util.initialize(datos)) {
            ObjectAdapter adaptador = com.createObjectAdapter("Callback");
            adaptador.activate();

            for (int i = 1; i <= n; i++) {
                String usuario = String.format("%s%02d", prefijo, i);
                String clave = claveFija.isEmpty() ? usuario : claveFija;
                ModeloRed modelo = new ModeloRed(10);              // cada operador con su propio modelo
                ConexionServicios c = new ConexionServicios(com, adaptador, modelo, latencias);
                try {
                    Sesion s = c.iniciarSesion(usuario, clave);
                    zonasPorOperador.put(usuario, new HashSet<>(Arrays.asList(s.zonas)));
                    modelo.aplicarFoto(c.suscribir());
                    conexiones.add(c);
                    String op = usuario;
                    vigilantes.add(new VigilanteSuscripcion(c, modelo, usuario, clave,
                            t -> registrar(eventosReconexion, op, "PERDIDA: " + t),
                            t -> registrar(eventosReconexion, op, "RECONEXION: " + t)));
                    modelos.put(usuario, modelo);
                    System.out.println("Sonda: " + usuario + " suscrito a " + new TreeSet<>(zonasPorOperador.get(usuario))
                            + " (foto inicial: " + modelo.estadosEnFotos() + " transformadores, "
                            + modelo.criticosEnFotos() + " ya criticos)");
                } catch (SmartGrid.ErrorAmi e) {
                    throw new IllegalStateException("No se pudo abrir la sesion de " + usuario + ": " + e.razon, e);
                }
            }
            System.out.println("Sonda: " + n + " operadores suscritos; midiendo " + duracionSeg + " s...");
            if (vigilanciaSeg > 0) {   // un solo hilo revisa a todos los operadores cada vigilanciaSeg
                ScheduledExecutorService vigilancia = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread h = new Thread(r, "vigilancia-sonda");
                    h.setDaemon(true);
                    return h;
                });
                try {
                    vigilancia.scheduleWithFixedDelay(() -> vigilantes.forEach(VigilanteSuscripcion::revisar),
                            vigilanciaSeg, vigilanciaSeg, TimeUnit.SECONDS);
                    Thread.sleep(duracionSeg * 1000L);
                } finally {
                    vigilancia.shutdownNow();
                    vigilancia.awaitTermination(10, TimeUnit.SECONDS);   // que no re-suscriba mientras se cierra
                }
            } else {
                Thread.sleep(duracionSeg * 1000L);
            }
            textoSuscripcion = describirSuscripciones(zonasPorOperador, modelos);   // antes de cerrar
            if (!eventosReconexion.isEmpty()) {
                textoSuscripcion += "AVISO: hubo perdida o re-suscripcion durante la medicion (puede haber notificaciones perdidas):\n"
                        + String.join("\n", eventosReconexion) + "\n";
            }
            for (ConexionServicios c : conexiones) {
                c.cerrar();
            }
        }

        // ---- resultados ----
        List<RegistroLatencias.Medida> medidas = latencias.copia();
        Path csv = carpeta.resolve("latencias_" + idCorrida + ".csv");
        List<String> filas = new ArrayList<>();
        filas.add("operador,zona,transformerId,estado,tsEmisionOrigen,tsRecibido,latenciaMs");
        int zonaNoAsignada = 0;
        Map<String, Integer> porOperador = new TreeMap<>();
        Map<String, List<Long>> latenciasPorOperador = new HashMap<>();
        List<Long> todas = new ArrayList<>();
        for (RegistroLatencias.Medida m : medidas) {
            filas.add(m.operador() + "," + m.zona().replace(',', ';') + "," + m.transformerId() + "," + m.estado() + ","
                    + m.tsEmisionOrigen() + "," + m.tsRecibido() + "," + m.latenciaMs());
            porOperador.merge(m.operador(), 1, Integer::sum);
            latenciasPorOperador.computeIfAbsent(m.operador(), k -> new ArrayList<>()).add(m.latenciaMs());
            todas.add(m.latenciaMs());
            Set<String> asignadas = zonasPorOperador.get(m.operador());
            if (asignadas == null || !asignadas.contains(m.zona())) {
                zonaNoAsignada++;
            }
        }
        Files.write(csv, filas, StandardCharsets.UTF_8);
        Collections.sort(todas);

        StringBuilder sb = new StringBuilder();
        sb.append("Resumen de la sonda (corrida ").append(idCorrida).append(")\n");
        sb.append("Operadores: ").append(n).append(", duracion: ").append(duracionSeg).append(" s\n");
        sb.append("Cliente.VigilanciaSeg: ").append(vigilanciaSeg).append(" (0 = sin vigilancia)\n");
        sb.append("Notificaciones recibidas (una por cambio): ").append(medidas.size())
                .append(", descartadas por tope: ").append(latencias.descartadas()).append('\n');
        sb.append("Notificaciones de zona NO asignada al operador: ").append(zonaNoAsignada).append('\n');
        sb.append(textoSuscripcion);
        sb.append(String.format("Latencia ms: p50=%d p95=%d p99=%d max=%d%n",
                RegistroLatencias.percentil(todas, 50), RegistroLatencias.percentil(todas, 95),
                RegistroLatencias.percentil(todas, 99), todas.isEmpty() ? 0 : todas.get(todas.size() - 1)));
        sb.append("Por operador (notificaciones, p95 ms):\n");
        for (Map.Entry<String, Integer> e : porOperador.entrySet()) {
            List<Long> l = latenciasPorOperador.get(e.getKey());
            Collections.sort(l);
            sb.append(String.format("  %s: %d, %d%n", e.getKey(), e.getValue(), RegistroLatencias.percentil(l, 95)));
        }
        String texto = sb.toString();
        Path resumen = carpeta.resolve("resumen_" + idCorrida + ".txt");
        Files.writeString(resumen, texto, StandardCharsets.UTF_8);
        return new Resultado(csv, resumen, medidas.size(), zonaNoAsignada, porOperador, texto);
    }
}
