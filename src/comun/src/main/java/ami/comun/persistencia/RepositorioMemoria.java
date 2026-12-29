package ami.comun.persistencia;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceTransformador;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.SenalCritica;
import SmartGrid.Topologia;
import SmartGrid.UsuarioRegistrado;
import ami.comun.seguridad.Hash;
import ami.comun.util.Tiempo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * C3 Repositorio en memoria: misma semantica que RepositorioJdbc, sin PostgreSQL (pruebas y demos).
 * Seguro entre hilos (lo mutable va bajo un solo candado: es una herramienta de prueba, no de rendimiento).
 * Lecturas y eventos: se cuentan todos, pero solo se retienen los ultimos "limite" (no crece sin fin).
 */
public class RepositorioMemoria implements RepositorioDatos {

    /** Entrada de la bandeja de entrada (Reliable Messaging, destino). */
    private static final class EntradaBandeja {
        final SenalCritica senal;
        boolean procesada = false;

        EntradaBandeja(SenalCritica senal) {
            this.senal = senal;
        }
    }

    private final int limite;
    private final Object candado = new Object();
    private final AtomicLong lecturasGuardadas = new AtomicLong();
    private final AtomicLong eventosGuardados = new AtomicLong();
    private final Deque<Lectura> ultimasLecturas = new ArrayDeque<>();
    private final Deque<EventoRed> ultimosEventos = new ArrayDeque<>();
    private final Map<String, EntradaBandeja> bandeja = new LinkedHashMap<>();    // orden de llegada
    private final Map<String, EstadoTransformador> estados = new ConcurrentHashMap<>();
    private final Map<String, UsuarioRegistrado> usuarios = new ConcurrentHashMap<>();
    private final Map<String, ResultadoAnalitica> resultados = new ConcurrentHashMap<>();
    private final Map<String, ReporteCampo> reportes = new ConcurrentHashMap<>();
    private volatile String ultimaCorrida = null;      // id de la ultima corrida de analitica recibida
    private volatile Topologia topologia = new Topologia(new SmartGrid.Circuito[0],
            new SmartGrid.Transformador[0], new SmartGrid.Medidor[0]);

    /** @param limite cuantas lecturas (y cuantos eventos) se retienen como maximo; los contadores cuentan todo */
    public RepositorioMemoria(int limite) {
        this.limite = Math.max(limite, 0);
    }

    public RepositorioMemoria() {
        this(10_000);
    }

    // ---------------------------------------------------------------- lecturas y eventos

    @Override
    public void guardarLecturas(String idCorrida, Lectura[] lote) {
        synchronized (candado) {
            for (Lectura l : lote) {
                retener(ultimasLecturas, l);
            }
        }
        lecturasGuardadas.addAndGet(lote.length);
    }

    @Override
    public void guardarEventos(String idCorrida, EventoRed[] eventos) {
        synchronized (candado) {
            for (EventoRed e : eventos) {
                retener(ultimosEventos, e);
            }
        }
        eventosGuardados.addAndGet(eventos.length);
    }

    private <T> void retener(Deque<T> cola, T elemento) {
        if (limite == 0) {
            return;
        }
        if (cola.size() >= limite) {
            cola.removeFirst();
        }
        cola.addLast(elemento);
    }

    // ---------------------------------------------------------------- bandeja (Reliable Messaging)

    @Override
    public String[] registrarEnBandeja(String idCorrida, SenalCritica[] recibidas) {
        List<String> pendientes = new ArrayList<>();
        synchronized (candado) {
            for (SenalCritica s : recibidas) {
                if (s == null || s.idMensaje == null || s.idMensaje.isEmpty() || s.lectura == null) {
                    continue;                                   // senal invalida: se descarta, como en JDBC
                }
                EntradaBandeja e = bandeja.computeIfAbsent(s.idMensaje, k -> new EntradaBandeja(s));
                if (!e.procesada) {
                    pendientes.add(s.idMensaje);
                }
            }
        }
        return pendientes.toArray(new String[0]);
    }

    @Override
    public int guardarEventosCriticos(String idCorrida, EventoRed[] eventos, String[] idsMensaje) throws ErrorAmi {
        for (EventoRed e : eventos) {
            if (e.idMensaje == null || e.idMensaje.isEmpty()) {
                throw new ErrorAmi("Un evento critico sin idMensaje no se puede guardar de forma idempotente: "
                        + e.meterId + " " + e.codigoEvento);
            }
        }
        int insertados = 0;
        synchronized (candado) {
            List<String> reclamados = new ArrayList<>();
            for (String id : idsMensaje) {
                EntradaBandeja b = bandeja.get(id);
                if (b != null && !b.procesada) {
                    b.procesada = true;                         // "reclama" el mensaje
                    reclamados.add(id);
                }
            }
            for (EventoRed e : eventos) {
                if (reclamados.contains(e.idMensaje)) {
                    retener(ultimosEventos, e);
                    insertados++;
                }
            }
        }
        eventosGuardados.addAndGet(insertados);
        return insertados;
    }

    @Override
    public void marcarProcesadas(String[] idsMensaje) {
        synchronized (candado) {
            for (String id : idsMensaje) {
                EntradaBandeja b = bandeja.get(id);
                if (b != null) {
                    b.procesada = true;
                }
            }
        }
    }

    @Override
    public SenalCritica[] pendientesBandeja(int maximo) {
        List<SenalCritica> salida = new ArrayList<>();
        synchronized (candado) {
            for (EntradaBandeja b : bandeja.values()) {
                if (salida.size() >= maximo) {
                    break;
                }
                if (!b.procesada) {
                    salida.add(b.senal);
                }
            }
        }
        return salida.toArray(new SenalCritica[0]);
    }

    // ---------------------------------------------------------------- estado, topologia, usuarios

    @Override
    public void guardarEstados(EstadoTransformador[] nuevos) {
        for (EstadoTransformador e : nuevos) {
            estados.put(e.transformerId, e);
        }
    }

    @Override
    public EstadoTransformador[] obtenerEstados() {
        return new TreeMap<>(estados).values().toArray(new EstadoTransformador[0]);
    }

    @Override
    public Topologia obtenerTopologia() {
        return topologia;
    }

    @Override
    public void cargarTopologia(Topologia t) {
        topologia = t;
    }

    @Override
    public UsuarioRegistrado buscarUsuario(String usuario) throws AccesoDenegado {
        UsuarioRegistrado u = usuario == null ? null : usuarios.get(usuario);
        if (u == null) {
            throw new AccesoDenegado("usuario desconocido");
        }
        return u;
    }

    /** Agrega un usuario (la clave se guarda como hash SHA-256, igual que seguridad.usuario). */
    public void agregarUsuario(String usuario, String clave, Rol rol, String... zonas) {
        usuarios.put(usuario, new UsuarioRegistrado(usuario, Hash.sha256Hex(clave), rol, zonas));
    }

    /**
     * Usuarios de DEMOSTRACION como en sql/02_semilla.sql (la clave es igual al usuario): 30 operadores
     * repartidos por turnos entre las zonas, 2 analistas y 1 administrador con todas las zonas.
     */
    public void sembrarUsuariosDemo(List<String> zonas) {
        for (int n = 1; n <= 30; n++) {
            String u = String.format("operador%02d", n);
            String[] suyas = zonas.isEmpty() ? new String[0] : new String[] {zonas.get((n - 1) % zonas.size())};
            agregarUsuario(u, u, Rol.Operador, suyas);
        }
        String[] todas = zonas.toArray(new String[0]);
        agregarUsuario("analista01", "analista01", Rol.Analista, todas);
        agregarUsuario("analista02", "analista02", Rol.Analista, todas);
        agregarUsuario("admin01", "admin01", Rol.Administrador, todas);
        // R14: tercero externo (regulador). Rol Operador y UNA sola zona: la menor (igual que sql/02_semilla.sql).
        String[] suya = zonas.isEmpty() ? new String[0] : new String[] {Collections.min(zonas)};
        agregarUsuario("regulador01", "regulador01", Rol.Operador, suya);
    }

    // ---------------------------------------------------------------- analitica y reportes

    @Override
    public void guardarResultado(ResultadoAnalitica r) {
        resultados.put(r.idCorrida, r);                          // idempotente por idCorrida
        ultimaCorrida = r.idCorrida;
    }

    @Override
    public void guardarResultado(ResultadoAnalitica r, long inicioMs) {
        guardarResultado(r);                                     // en memoria no se guardan los instantes
    }

    @Override
    public BalanceTransformador[] consultarBalance(String idCorrida, int mes) {
        ResultadoAnalitica r = resultados.get(idCorrida);
        if (r == null) {
            return new BalanceTransformador[0];
        }
        List<BalanceTransformador> salida = new ArrayList<>();
        for (BalanceTransformador b : r.porTransformador) {
            if (mes <= 0 || b.mes == mes) {
                salida.add(b);
            }
        }
        return salida.toArray(new BalanceTransformador[0]);
    }

    @Override
    public String ultimaCorrida() {
        return ultimaCorrida;
    }

    /** R14: cuenta los eventos retenidos de un codigo por transformador y mes; quita duplicados por medidor e instante.
     *  En memoria solo hay eventos retenidos (acotados), asi que puede dar menos que JDBC. */
    @Override
    public Map<String, Integer> contarEventos(String codigo, int mesDesde, int mesHasta) {
        Map<String, Integer> cuenta = new java.util.HashMap<>();
        Set<String> vistos = new HashSet<>();
        for (EventoRed e : eventosRetenidos()) {
            int mes = Tiempo.mes(e.tsMedicion);
            if (!e.codigoEvento.equals(codigo) || mes < mesDesde || mes > mesHasta) {
                continue;
            }
            if (!vistos.add(e.meterId + "|" + e.tsMedicion)) {
                continue;                                       // el mismo medidor en el mismo instante: duplicado
            }
            cuenta.merge(e.transformerId + "|" + mes, 1, Integer::sum);
        }
        return cuenta;
    }

    @Override
    public void guardarReporte(ReporteCampo r) {
        reportes.put(r.idReporte, r);                            // upsert por idReporte
    }

    @Override
    public void cerrar() {
        // nada que cerrar
    }

    // ---------------------------------------------------------------- consultas para pruebas y metricas

    public long lecturasGuardadas() {
        return lecturasGuardadas.get();
    }

    public long eventosGuardados() {
        return eventosGuardados.get();
    }

    public int reportesGuardados() {
        return reportes.size();
    }

    public int pendientesEnBandeja() {
        return pendientesBandeja(Integer.MAX_VALUE).length;
    }

    /** Ultimo estado guardado de cada transformador (copia ordenada por id). */
    public Map<String, EstadoTransformador> estadosGuardados() {
        return new TreeMap<>(estados);
    }

    /** Copia de los ultimos eventos retenidos. */
    public List<EventoRed> eventosRetenidos() {
        synchronized (candado) {
            return new ArrayList<>(ultimosEventos);
        }
    }
}
