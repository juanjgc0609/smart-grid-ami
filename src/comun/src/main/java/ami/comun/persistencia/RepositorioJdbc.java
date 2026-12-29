package ami.comun.persistencia;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import SmartGrid.Circuito;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.EventoRed;
import SmartGrid.Lectura;
import SmartGrid.Medidor;
import SmartGrid.ReporteCampo;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.SenalCritica;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import SmartGrid.UsuarioRegistrado;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * C3 RepositorioDatosRed (logica JDBC). Corresponde uno a uno con la interfaz Slice SmartGrid.RepositorioDatosRed.
 * - Grupo pequeno de conexiones propio (ArrayBlockingQueue): varios hilos escriben a la vez sin pasar de N conexiones.
 * - Inserciones por lote (addBatch) y una transaccion por lote.
 * - Cualquier error SQL se convierte en SmartGrid.ErrorAmi con la razon.
 * El monolito usa esta clase directamente; en la distribuida la usa el servant del servicio "repositorio".
 * Nota: todos los metodos declaran "throws ErrorAmi" (tambien los que en Slice no lo declaran);
 * el servant debe envolverlos en una excepcion no declarada si hace falta.
 */
public class RepositorioJdbc implements RepositorioDatos {

    /** Trozo de trabajo JDBC que corre dentro de una transaccion. */
    private interface Trabajo<T> {
        T ejecutar(Connection c) throws SQLException;
    }

    private static final Logger LOG = Logger.getLogger(RepositorioJdbc.class.getName());
    public static final int TAMANO_GRUPO_POR_DEFECTO = 4;
    private static final int ESPERA_CONEXION_SEG = 30;

    private final ConexionBD conexionBD;
    // Grupo de conexiones propio (sin librerias): las conexiones libres esperan en esta cola.
    private final BlockingQueue<Connection> libres;
    private final int tamanoGrupo;
    private int abiertas = 0;                 // conexiones creadas hasta ahora (libres + en uso); protegido por "this"

    public RepositorioJdbc(ConexionBD conexionBD) {
        this(conexionBD, TAMANO_GRUPO_POR_DEFECTO);
    }

    /** @param tamanoGrupo maximo de conexiones abiertas a la vez (y de transacciones simultaneas) */
    public RepositorioJdbc(ConexionBD conexionBD, int tamanoGrupo) {
        if (tamanoGrupo < 1) {
            throw new IllegalArgumentException("El grupo de conexiones necesita al menos 1 conexion");
        }
        this.conexionBD = conexionBD;
        this.tamanoGrupo = tamanoGrupo;
        this.libres = new ArrayBlockingQueue<>(tamanoGrupo);
    }

    // ---------------------------------------------------------------- infraestructura

    private Connection abrirNueva() throws SQLException {
        Connection c = conexionBD.abrir();
        c.setAutoCommit(false);
        return c;
    }

    /**
     * Toma una conexion del grupo: una libre, o abre una nueva si aun no se llego al tamano, o espera.
     * Una conexion libre se valida con isValid; si esta rota se cierra y se abre otra en su lugar.
     */
    private Connection tomar() throws SQLException {
        Connection c = libres.poll();
        if (c == null) {
            synchronized (this) {
                if (abiertas < tamanoGrupo) {
                    abiertas++;
                    try {
                        return abrirNueva();
                    } catch (SQLException e) {
                        abiertas--;               // no se pudo abrir: el cupo queda libre
                        throw e;
                    }
                }
            }
            try {
                c = libres.poll(ESPERA_CONEXION_SEG, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException("Interrumpido esperando una conexion del grupo", e);
            }
            if (c == null) {
                throw new SQLException("Ninguna conexion del grupo se libero en " + ESPERA_CONEXION_SEG + " s");
            }
        }
        boolean buena;
        try {
            buena = !c.isClosed() && c.isValid(2);
        } catch (SQLException e) {
            buena = false;
        }
        if (!buena) {
            cerrarSilencioso(c);
            try {
                c = abrirNueva();
            } catch (SQLException e) {
                libres.offer(c);                  // el cupo sigue siendo nuestro: se revalida en el proximo uso
                throw e;
            }
        }
        return c;
    }

    /** Devuelve la conexion al grupo (si quedo rota se detecta con isValid en el siguiente uso). */
    private void devolver(Connection c) {
        libres.offer(c);
    }

    private static void cerrarSilencioso(Connection c) {
        try {
            c.close();
        } catch (SQLException e) {
            // ya no importa
        }
    }

    /** Cierra las conexiones libres del grupo (las que estan en uso se cierran al terminar su transaccion en curso). */
    public void cerrar() {
        Connection c;
        while ((c = libres.poll()) != null) {
            cerrarSilencioso(c);
            synchronized (this) {
                abiertas--;
            }
        }
    }

    /** Ejecuta el trabajo en una transaccion: commit si sale bien, rollback si falla. */
    private <T> T enTransaccion(String que, Trabajo<T> trabajo) throws ErrorAmi {
        Connection c = null;
        try {
            c = tomar();
            try {
                T resultado = trabajo.ejecutar(c);
                c.commit();
                return resultado;
            } catch (SQLException | RuntimeException e) {
                try {
                    c.rollback();
                } catch (SQLException ignorada) {
                    cerrarSilencioso(c);          // quedo rota: isValid la detecta y se reabre
                }
                throw e;
            }
        } catch (SQLException e) {
            throw new ErrorAmi("Error de base de datos en " + que + ": " + e.getMessage(), e);
        } finally {
            if (c != null) {
                devolver(c);
            }
        }
    }

    static LocalDateTime aFecha(long epochMs) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneOffset.UTC);
    }

    // ---------------------------------------------------------------- lecturas y eventos

    public void guardarLecturas(String idCorrida, Lectura[] lote) throws ErrorAmi {
        if (lote.length == 0) {
            return;
        }
        String sql = "INSERT INTO telemetria.lectura (meter_id, transformer_id, ts_medicion, voltaje_rms, "
                + "potencia_activa_kw, energia_acumulada_kwh, codigo_evento, ts_emision, id_corrida) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        enTransaccion("guardarLecturas", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (Lectura l : lote) {
                    ps.setString(1, l.meterId);
                    ps.setString(2, l.transformerId);
                    ps.setObject(3, aFecha(l.tsMedicion));
                    ps.setDouble(4, l.voltajeRms);
                    ps.setDouble(5, l.potenciaActivaKw);
                    ps.setDouble(6, l.energiaAcumuladaKwh);
                    ps.setString(7, l.codigoEvento);
                    ps.setLong(8, l.tsEmision);
                    ps.setString(9, idCorrida);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    public void guardarEventos(String idCorrida, EventoRed[] eventos) throws ErrorAmi {
        if (eventos.length == 0) {
            return;
        }
        String sql = "INSERT INTO telemetria.evento (id_corrida, meter_id, transformer_id, ts_medicion, "
                + "codigo_evento, categoria, prioridad, id_mensaje, ts_emision) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        enTransaccion("guardarEventos", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (EventoRed e : eventos) {
                    ps.setString(1, idCorrida);
                    ps.setString(2, e.meterId);
                    ps.setString(3, e.transformerId);
                    ps.setObject(4, aFecha(e.tsMedicion));
                    ps.setString(5, e.codigoEvento);
                    ps.setString(6, e.categoria);
                    ps.setInt(7, e.prioridad);
                    // idMensaje vacio = evento sin envio confiable: se guarda NULL (no cuenta para duplicados)
                    ps.setString(8, e.idMensaje == null || e.idMensaje.isEmpty() ? null : e.idMensaje);
                    ps.setLong(9, e.tsEmision);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- bandeja de entrada (Reliable Messaging)

    /**
     * Reliable Messaging, destino: registra el lote (INSERT ... ON CONFLICT DO NOTHING) y devuelve los id que
     * quedan PENDIENTES: los nuevos y los ya registrados que aun no se procesaron. Asi, si el RMD se cae entre
     * "insertar" y "encolar", el reintento del emisor vuelve a encolarlos.
     */
    public String[] registrarEnBandeja(String idCorrida, SenalCritica[] recibidas) throws ErrorAmi {
        // Se descartan (con registro en el log) las senales invalidas ANTES de abrir la transaccion:
        // una senal mala no debe impedir registrar las buenas. El servicio que llama debe confirmar (ack)
        // tambien las descartadas, o el emisor las reintentaria para siempre.
        List<SenalCritica> validas = new ArrayList<>();
        for (SenalCritica s : recibidas) {
            String motivo = motivoInvalido(s);
            if (motivo == null) {
                validas.add(s);
            } else {
                LOG.warning("Senal critica descartada (" + motivo + "): "
                        + (s == null ? "null" : s.idMensaje));
            }
        }
        SenalCritica[] senales = validas.toArray(new SenalCritica[0]);
        if (senales.length == 0) {
            return new String[0];
        }
        String sqlInsert = "INSERT INTO telemetria.inbox_mensaje (id_mensaje, id_corrida, origen_id, seq, payload) "
                + "VALUES (?, ?, ?, ?, ?) ON CONFLICT (id_mensaje) DO NOTHING";
        String sqlPendientes = "SELECT id_mensaje FROM telemetria.inbox_mensaje "
                + "WHERE id_mensaje = ANY (?) AND estado = 'PENDIENTE'";
        return enTransaccion("registrarEnBandeja", c -> {
            String[] ids = new String[senales.length];
            try (PreparedStatement ps = c.prepareStatement(sqlInsert)) {
                for (int i = 0; i < senales.length; i++) {
                    SenalCritica s = senales[i];
                    ids[i] = s.idMensaje;
                    ps.setString(1, s.idMensaje);
                    ps.setString(2, idCorrida);
                    ps.setString(3, s.origenId);
                    ps.setLong(4, s.seq);
                    ps.setString(5, SerializadorLectura.serializar(s.lectura));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            Set<String> pendientes = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement(sqlPendientes)) {
                ps.setArray(1, c.createArrayOf("text", ids));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        pendientes.add(rs.getString(1));
                    }
                }
            }
            List<String> salida = new ArrayList<>();      // se conserva el orden de llegada
            for (String id : ids) {
                if (pendientes.remove(id)) {
                    salida.add(id);
                }
            }
            return salida.toArray(new String[0]);
        });
    }

    /** Por que una senal no se puede registrar, o null si esta bien. */
    private static String motivoInvalido(SenalCritica s) {
        if (s == null) {
            return "senal nula";
        }
        if (s.idMensaje == null || s.idMensaje.isEmpty() || s.origenId == null) {
            return "idMensaje u origenId vacio";
        }
        return SerializadorLectura.motivoInvalido(s.lectura);
    }

    /**
     * Guarda los eventos criticos y marca PROCESADO sus mensajes en UNA transaccion. El UPDATE ... WHERE
     * estado = 'PENDIENTE' RETURNING "reclama" los mensajes: solo se insertan los eventos de los mensajes
     * reclamados. Si el lote se reprocesa (p. ej. el RMD se cayo despues del commit) no reclama nada y no
     * inserta nada: el reprocesamiento es idempotente por idMensaje. Dos hilos con el mismo mensaje: el segundo
     * espera el bloqueo de fila, ve PROCESADO y no inserta.
     *
     * @param idsMensaje ids a marcar procesados (pueden ser mas que los eventos)
     * @return cuantos eventos se insertaron
     */
    public int guardarEventosCriticos(String idCorrida, EventoRed[] eventos, String[] idsMensaje) throws ErrorAmi {
        for (EventoRed e : eventos) {
            if (e.idMensaje == null || e.idMensaje.isEmpty()) {
                throw new ErrorAmi("Un evento critico sin idMensaje no se puede guardar de forma idempotente: "
                        + e.meterId + " " + e.codigoEvento);
            }
        }
        if (idsMensaje.length == 0) {
            return 0;
        }
        String sqlReclamar = "UPDATE telemetria.inbox_mensaje SET estado = 'PROCESADO' "
                + "WHERE id_mensaje = ANY (?) AND estado = 'PENDIENTE' RETURNING id_mensaje";
        String sqlEvento = "INSERT INTO telemetria.evento (id_corrida, meter_id, transformer_id, ts_medicion, "
                + "codigo_evento, categoria, prioridad, id_mensaje, ts_emision) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        return enTransaccion("guardarEventosCriticos", c -> {
            Set<String> reclamados = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement(sqlReclamar)) {
                ps.setArray(1, c.createArrayOf("text", idsMensaje));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        reclamados.add(rs.getString(1));
                    }
                }
            }
            int insertados = 0;
            try (PreparedStatement ps = c.prepareStatement(sqlEvento)) {
                for (EventoRed e : eventos) {
                    if (!reclamados.contains(e.idMensaje)) {
                        continue;                      // ya procesado (o nunca registrado): no se duplica
                    }
                    ps.setString(1, idCorrida);
                    ps.setString(2, e.meterId);
                    ps.setString(3, e.transformerId);
                    ps.setObject(4, aFecha(e.tsMedicion));
                    ps.setString(5, e.codigoEvento);
                    ps.setString(6, e.categoria);
                    ps.setInt(7, e.prioridad);
                    ps.setString(8, e.idMensaje);
                    ps.setLong(9, e.tsEmision);
                    ps.addBatch();
                    insertados++;
                }
                if (insertados > 0) {
                    ps.executeBatch();
                }
            }
            return insertados;
        });
    }

    public void marcarProcesadas(String[] idsMensaje) throws ErrorAmi {
        if (idsMensaje.length == 0) {
            return;
        }
        enTransaccion("marcarProcesadas", c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE telemetria.inbox_mensaje SET estado = 'PROCESADO' WHERE id_mensaje = ?")) {
                for (String id : idsMensaje) {
                    ps.setString(1, id);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    /** Hasta "maximo" mensajes recibidos y aun no procesados (para recuperarlos tras una caida). */
    public SenalCritica[] pendientesBandeja(int maximo) throws ErrorAmi {
        return enTransaccion("pendientesBandeja", c -> {
            List<SenalCritica> salida = new ArrayList<>();
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id_mensaje, origen_id, seq, payload "
                         + "FROM telemetria.inbox_mensaje WHERE estado = 'PENDIENTE' ORDER BY recibido_en, origen_id, seq LIMIT " + Math.max(maximo, 0))) {
                while (rs.next()) {
                    salida.add(new SenalCritica(rs.getString(1), rs.getString(2), rs.getLong(3),
                            SerializadorLectura.deserializar(rs.getString(4))));
                }
            }
            return salida.toArray(new SenalCritica[0]);
        });
    }

    // ---------------------------------------------------------------- estado de la red

    /** Upsert del ultimo estado de cada transformador. */
    public void guardarEstados(EstadoTransformador[] estados) throws ErrorAmi {
        if (estados.length == 0) {
            return;
        }
        String sql = "INSERT INTO telemetria.estado_transformador (transformer_id, circuit_id, zona, estado, "
                + "ultimo_evento, ts_medicion, ts_emision_origen, actualizado_en) VALUES (?, ?, ?, ?, ?, ?, ?, now()) "
                + "ON CONFLICT (transformer_id) DO UPDATE SET circuit_id = EXCLUDED.circuit_id, zona = EXCLUDED.zona, "
                + "estado = EXCLUDED.estado, ultimo_evento = EXCLUDED.ultimo_evento, ts_medicion = EXCLUDED.ts_medicion, "
                + "ts_emision_origen = EXCLUDED.ts_emision_origen, actualizado_en = now()";
        enTransaccion("guardarEstados", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (EstadoTransformador e : estados) {
                    ps.setString(1, e.transformerId);
                    ps.setString(2, e.circuitId);
                    ps.setString(3, e.zona);
                    ps.setString(4, e.estado.name());
                    ps.setString(5, e.ultimoEvento);
                    ps.setLong(6, e.tsMedicion);
                    ps.setLong(7, e.tsEmisionOrigen);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    /** Ultimo estado guardado de cada transformador (simetrico con guardarEstados). */
    public EstadoTransformador[] obtenerEstados() throws ErrorAmi {
        return enTransaccion("obtenerEstados", c -> {
            List<EstadoTransformador> salida = new ArrayList<>();
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT transformer_id, circuit_id, zona, estado, ultimo_evento, "
                         + "ts_medicion, ts_emision_origen FROM telemetria.estado_transformador ORDER BY transformer_id")) {
                while (rs.next()) {
                    EstadoOperativo estado;
                    try {
                        estado = EstadoOperativo.valueOf(rs.getString(4));
                    } catch (IllegalArgumentException e) {
                        System.err.println("obtenerEstados: estado desconocido '" + rs.getString(4)
                                + "' en " + rs.getString(1) + "; se omite la fila");
                        continue;
                    }
                    salida.add(new EstadoTransformador(rs.getString(1), rs.getString(2), rs.getString(3),
                            estado, rs.getString(5), rs.getLong(6), rs.getLong(7)));
                }
            }
            return salida.toArray(new EstadoTransformador[0]);
        });
    }

    // ---------------------------------------------------------------- topologia

    public Topologia obtenerTopologia() throws ErrorAmi {
        return enTransaccion("obtenerTopologia", c -> {
            List<Circuito> circuitos = new ArrayList<>();
            List<Transformador> transformadores = new ArrayList<>();
            List<Medidor> medidores = new ArrayList<>();
            try (Statement st = c.createStatement()) {
                try (ResultSet rs = st.executeQuery("SELECT circuit_id, nombre, subestacion_id, zona, "
                        + "tension_nominal_kv FROM topologia.circuito ORDER BY circuit_id")) {
                    while (rs.next()) {
                        circuitos.add(new Circuito(rs.getString(1), rs.getString(2), rs.getString(3),
                                rs.getString(4), rs.getDouble(5)));
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT transformer_id, circuit_id, macromedidor_id, capacidad_kva, "
                        + "latitud, longitud, barrio FROM topologia.transformador ORDER BY transformer_id")) {
                    while (rs.next()) {
                        transformadores.add(new Transformador(rs.getString(1), rs.getString(2), rs.getString(3),
                                rs.getDouble(4), rs.getDouble(5), rs.getDouble(6), rs.getString(7)));
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT meter_id, transformer_id, tipo_usuario, latitud, "
                        + "longitud, estrato FROM topologia.medidor ORDER BY meter_id")) {
                    while (rs.next()) {
                        medidores.add(new Medidor(rs.getString(1), rs.getString(2), rs.getString(3),
                                rs.getDouble(4), rs.getDouble(5), rs.getInt(6)));
                    }
                }
            }
            return new Topologia(circuitos.toArray(new Circuito[0]), transformadores.toArray(new Transformador[0]),
                    medidores.toArray(new Medidor[0]));
        });
    }

    /** Carga (upsert) la topologia completa: la usa CargadorDatos. Respeta el orden de las claves foraneas. */
    public void cargarTopologia(Topologia t) throws ErrorAmi {
        enTransaccion("cargarTopologia", c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO topologia.circuito (circuit_id, nombre, "
                    + "subestacion_id, zona, tension_nominal_kv) VALUES (?, ?, ?, ?, ?) ON CONFLICT (circuit_id) DO UPDATE "
                    + "SET nombre = EXCLUDED.nombre, subestacion_id = EXCLUDED.subestacion_id, zona = EXCLUDED.zona, "
                    + "tension_nominal_kv = EXCLUDED.tension_nominal_kv")) {
                for (Circuito x : t.circuitos) {
                    ps.setString(1, x.circuitId);
                    ps.setString(2, x.nombre);
                    ps.setString(3, x.subestacionId);
                    ps.setString(4, x.zona);
                    ps.setDouble(5, x.tensionNominalKv);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO topologia.transformador (transformer_id, "
                    + "circuit_id, macromedidor_id, capacidad_kva, latitud, longitud, barrio) VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (transformer_id) DO UPDATE SET circuit_id = EXCLUDED.circuit_id, "
                    + "macromedidor_id = EXCLUDED.macromedidor_id, capacidad_kva = EXCLUDED.capacidad_kva, "
                    + "latitud = EXCLUDED.latitud, longitud = EXCLUDED.longitud, barrio = EXCLUDED.barrio")) {
                for (Transformador x : t.transformadores) {
                    ps.setString(1, x.transformerId);
                    ps.setString(2, x.circuitId);
                    ps.setString(3, x.macromedidorId);
                    ps.setDouble(4, x.capacidadKva);
                    ps.setDouble(5, x.latitud);
                    ps.setDouble(6, x.longitud);
                    ps.setString(7, x.barrio);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO topologia.medidor (meter_id, transformer_id, "
                    + "tipo_usuario, latitud, longitud, estrato) VALUES (?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (meter_id) DO UPDATE SET transformer_id = EXCLUDED.transformer_id, "
                    + "tipo_usuario = EXCLUDED.tipo_usuario, latitud = EXCLUDED.latitud, longitud = EXCLUDED.longitud, "
                    + "estrato = EXCLUDED.estrato")) {
                for (Medidor x : t.medidores) {
                    ps.setString(1, x.meterId);
                    ps.setString(2, x.transformerId);
                    ps.setString(3, x.tipoUsuario);
                    ps.setDouble(4, x.latitud);
                    ps.setDouble(5, x.longitud);
                    ps.setInt(6, x.estrato);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- seguridad

    /** Devuelve el usuario con su hash y sus zonas. AccesoDenegado si no existe. */
    public UsuarioRegistrado buscarUsuario(String usuario) throws ErrorAmi, AccesoDenegado {
        UsuarioRegistrado u = enTransaccion("buscarUsuario", c -> {
            int id;
            String hash;
            String rol;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT usuario_id, clave_hash, rol FROM seguridad.usuario WHERE usuario = ?")) {
                ps.setString(1, usuario);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    id = rs.getInt(1);
                    hash = rs.getString(2);
                    rol = rs.getString(3);
                }
            }
            List<String> zonas = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT zona FROM seguridad.asignacion_zona WHERE usuario_id = ? ORDER BY zona")) {
                ps.setInt(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        zonas.add(rs.getString(1));
                    }
                }
            }
            return new UsuarioRegistrado(usuario, hash, aRol(rol), zonas.toArray(new String[0]));
        });
        if (u == null) {
            throw new AccesoDenegado("Usuario desconocido");
        }
        return u;
    }

    private static Rol aRol(String texto) {
        switch (texto) {
            case "OPERADOR":
                return Rol.Operador;
            case "ANALISTA":
                return Rol.Analista;
            case "ADMINISTRADOR":
                return Rol.Administrador;
            default:
                throw new IllegalStateException("Rol desconocido en la BD: " + texto);
        }
    }

    // ---------------------------------------------------------------- analitica

    /**
     * Guarda la corrida y todos sus balances en UNA transaccion (todo o nada). Idempotente por id_corrida:
     * si la corrida ya existia se reemplazan sus balances (se borran los anteriores antes de insertar).
     * El inicio se calcula como ahora - duracionMs; si quien mide conoce el inicio real, use la otra version.
     */
    @Override
    public void guardarResultado(ResultadoAnalitica r) throws ErrorAmi {
        guardarResultado(r, System.currentTimeMillis() - r.duracionMs);
    }

    /** Igual, con el instante real de inicio de la corrida (epoch ms, lo pasa quien la midio). fin = inicio + duracion. */
    @Override
    public void guardarResultado(ResultadoAnalitica r, long inicioMs) throws ErrorAmi {
        enTransaccion("guardarResultado", c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO telemetria.corrida_analitica (id_corrida, "
                    + "implementacion, trabajadores, inicio, fin, duracion_ms, cpu_ms_total, mem_pico_mb, "
                    + "carga_maquina, parametros, tareas_reasignadas, filas_sin_cuadrar) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (id_corrida) DO UPDATE SET implementacion = EXCLUDED.implementacion, "
                    + "trabajadores = EXCLUDED.trabajadores, inicio = EXCLUDED.inicio, fin = EXCLUDED.fin, "
                    + "duracion_ms = EXCLUDED.duracion_ms, cpu_ms_total = EXCLUDED.cpu_ms_total, "
                    + "mem_pico_mb = EXCLUDED.mem_pico_mb, carga_maquina = EXCLUDED.carga_maquina, "
                    + "parametros = EXCLUDED.parametros, tareas_reasignadas = EXCLUDED.tareas_reasignadas, "
                    + "filas_sin_cuadrar = EXCLUDED.filas_sin_cuadrar")) {
                ps.setString(1, r.idCorrida);
                ps.setString(2, r.implementacion);
                ps.setInt(3, r.trabajadores);
                ps.setObject(4, aFecha(inicioMs));
                ps.setObject(5, aFecha(inicioMs + r.duracionMs));
                ps.setLong(6, r.duracionMs);
                ps.setLong(7, r.cpuMsTotal);
                ps.setDouble(8, r.memPicoMb);
                ps.setString(9, r.cargaMaquina);
                ps.setString(10, r.parametros);
                ps.setInt(11, r.tareasReasignadas);
                ps.setInt(12, r.filasSinCuadrar);
                ps.executeUpdate();
            }
            // re-guardar una corrida: primero se borran sus balances anteriores (misma transaccion)
            for (String tabla : new String[] {"telemetria.balance_transformador", "telemetria.balance_circuito"}) {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + tabla + " WHERE id_corrida = ?")) {
                    ps.setString(1, r.idCorrida);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO telemetria.balance_transformador (id_corrida, "
                    + "transformer_id, mes, circuit_id, energia_inyectada_kwh, energia_medidores_kwh, perdidas_kwh, "
                    + "porcentaje_perdidas, clasificacion, medidores_con_datos, medidores_esperados, eventos_campo) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                for (BalanceTransformador b : r.porTransformador) {
                    ps.setString(1, r.idCorrida);
                    ps.setString(2, b.transformerId);
                    ps.setInt(3, b.mes);
                    ps.setString(4, b.circuitId);
                    ps.setDouble(5, b.energiaInyectadaKwh);
                    ps.setDouble(6, b.energiaMedidoresKwh);
                    ps.setDouble(7, b.perdidasKwh);
                    ps.setDouble(8, b.porcentajePerdidas);
                    ps.setString(9, b.clasificacion);
                    ps.setInt(10, b.medidoresConDatos);
                    ps.setInt(11, b.medidoresEsperados);
                    ps.setInt(12, b.eventosCampo);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO telemetria.balance_circuito (id_corrida, "
                    + "circuit_id, mes, energia_inyectada_kwh, energia_medidores_kwh, perdidas_kwh, porcentaje_perdidas, "
                    + "transformadores_criticos) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                for (BalanceCircuito b : r.porCircuito) {
                    ps.setString(1, r.idCorrida);
                    ps.setString(2, b.circuitId);
                    ps.setInt(3, b.mes);
                    ps.setDouble(4, b.energiaInyectadaKwh);
                    ps.setDouble(5, b.energiaMedidoresKwh);
                    ps.setDouble(6, b.perdidasKwh);
                    ps.setDouble(7, b.porcentajePerdidas);
                    ps.setInt(8, b.transformadoresCriticos);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    /** Balances por transformador de una corrida. mes &lt;= 0 significa todos los meses. */
    public BalanceTransformador[] consultarBalance(String idCorrida, int mes) throws ErrorAmi {
        String sql = "SELECT transformer_id, circuit_id, mes, energia_inyectada_kwh, energia_medidores_kwh, "
                + "perdidas_kwh, porcentaje_perdidas, clasificacion, medidores_con_datos, medidores_esperados, "
                + "eventos_campo FROM telemetria.balance_transformador WHERE id_corrida = ? "
                + (mes > 0 ? "AND mes = ? " : "") + "ORDER BY transformer_id, mes";
        return enTransaccion("consultarBalance", c -> {
            List<BalanceTransformador> salida = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, idCorrida);
                if (mes > 0) {
                    ps.setInt(2, mes);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        salida.add(new BalanceTransformador(rs.getString(1), rs.getString(2), rs.getInt(3),
                                rs.getDouble(4), rs.getDouble(5), rs.getDouble(6), rs.getDouble(7), rs.getString(8),
                                rs.getInt(9), rs.getInt(10), rs.getInt(11)));
                    }
                }
            }
            return salida.toArray(new BalanceTransformador[0]);
        });
    }

    /** Carga (upsert) el balance de referencia del dataset. Usa solo los campos que trae el CSV. */
    public void cargarReferencia(List<BalanceTransformador> filas) throws ErrorAmi {
        String sql = "INSERT INTO telemetria.balance_referencia (transformer_id, mes, circuit_id, "
                + "energia_inyectada_kwh, energia_medidores_kwh, perdidas_kwh, porcentaje_perdidas, clasificacion) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (transformer_id, mes) DO UPDATE SET "
                + "circuit_id = EXCLUDED.circuit_id, energia_inyectada_kwh = EXCLUDED.energia_inyectada_kwh, "
                + "energia_medidores_kwh = EXCLUDED.energia_medidores_kwh, perdidas_kwh = EXCLUDED.perdidas_kwh, "
                + "porcentaje_perdidas = EXCLUDED.porcentaje_perdidas, clasificacion = EXCLUDED.clasificacion";
        enTransaccion("cargarReferencia", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (BalanceTransformador b : filas) {
                    ps.setString(1, b.transformerId);
                    ps.setInt(2, b.mes);
                    ps.setString(3, b.circuitId);
                    ps.setDouble(4, b.energiaInyectadaKwh);
                    ps.setDouble(5, b.energiaMedidoresKwh);
                    ps.setDouble(6, b.perdidasKwh);
                    ps.setDouble(7, b.porcentajePerdidas);
                    ps.setString(8, b.clasificacion);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    /** Lee la referencia completa (los campos medidoresConDatos, medidoresEsperados y eventosCampo quedan en 0). */
    public List<BalanceTransformador> leerReferencia() throws ErrorAmi {
        return enTransaccion("leerReferencia", c -> {
            List<BalanceTransformador> salida = new ArrayList<>();
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT transformer_id, circuit_id, mes, energia_inyectada_kwh, "
                         + "energia_medidores_kwh, perdidas_kwh, porcentaje_perdidas, clasificacion "
                         + "FROM telemetria.balance_referencia ORDER BY transformer_id, mes")) {
                while (rs.next()) {
                    salida.add(new BalanceTransformador(rs.getString(1), rs.getString(2), rs.getInt(3),
                            rs.getDouble(4), rs.getDouble(5), rs.getDouble(6), rs.getDouble(7), rs.getString(8),
                            0, 0, 0));
                }
            }
            return salida;
        });
    }

    // ---------------------------------------------------------------- reportes de campo

    /** Upsert por id_reporte (idempotente: reenviar el mismo reporte no lo duplica). */
    public void guardarReporte(ReporteCampo r) throws ErrorAmi {
        String sql = "INSERT INTO telemetria.reporte_campo (id_reporte, fecha_hora, tecnico_id, transformer_id, "
                + "meter_id, tipo_evento, prioridad, estado_atencion, ts_emision) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (id_reporte) DO UPDATE SET fecha_hora = EXCLUDED.fecha_hora, "
                + "tecnico_id = EXCLUDED.tecnico_id, transformer_id = EXCLUDED.transformer_id, "
                + "meter_id = EXCLUDED.meter_id, tipo_evento = EXCLUDED.tipo_evento, prioridad = EXCLUDED.prioridad, "
                + "estado_atencion = EXCLUDED.estado_atencion, ts_emision = EXCLUDED.ts_emision";
        enTransaccion("guardarReporte", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, r.idReporte);
                ps.setObject(2, aFecha(r.fechaHora));
                ps.setString(3, r.tecnicoId);
                ps.setString(4, r.transformerId);
                ps.setString(5, r.meterId);
                ps.setString(6, r.tipoEvento);
                ps.setString(7, r.prioridad);
                ps.setString(8, r.estadoAtencion);
                ps.setLong(9, r.tsEmision);
                ps.executeUpdate();
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- R14: consulta externa

    /**
     * Cuenta eventos de un codigo por transformador y mes (clave "transformerId|mes"). Cuenta pares DISTINCT
     * (medidor, instante) para no sumar los duplicados que puede dejar el Reliable Messaging.
     * Cuenta eventos de TODAS las corridas de ingesta (no filtra por id_corrida; el balance si es de una corrida de
     * analitica). Usa extract(month ...), que no aprovecha el particionado (aceptable: telemetria.evento es pequena).
     */
    @Override
    public Map<String, Integer> contarEventos(String codigo, int mesDesde, int mesHasta) throws ErrorAmi {
        String sql = "SELECT transformer_id, extract(month FROM ts_medicion)::int AS mes, "
                + "count(DISTINCT (meter_id, ts_medicion)) FROM telemetria.evento "
                + "WHERE codigo_evento = ? AND extract(month FROM ts_medicion) BETWEEN ? AND ? "
                + "GROUP BY transformer_id, extract(month FROM ts_medicion)";
        return enTransaccion("contarEventos", c -> {
            Map<String, Integer> salida = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, codigo);
                ps.setInt(2, mesDesde);
                ps.setInt(3, mesHasta);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        salida.put(rs.getString(1) + "|" + rs.getInt(2), rs.getInt(3));
                    }
                }
            }
            return salida;
        });
    }

    /** Id de la corrida de analitica que termino mas recientemente; null si no hay ninguna. */
    @Override
    public String ultimaCorrida() throws ErrorAmi {
        String sql = "SELECT id_corrida FROM telemetria.corrida_analitica ORDER BY fin DESC NULLS LAST LIMIT 1";
        return enTransaccion("ultimaCorrida", c -> {
            try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        });
    }
}
