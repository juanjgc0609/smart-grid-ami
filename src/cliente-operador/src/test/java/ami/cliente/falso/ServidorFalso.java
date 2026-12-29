package ami.cliente.falso;

import SmartGrid.AccesoDenegado;
import SmartGrid.BalanceCircuito;
import SmartGrid.BalanceTransformador;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.GestorSesion;
import SmartGrid.ObservadorEstadoPrx;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Rol;
import SmartGrid.ServicioAnalitica;
import SmartGrid.ServicioEstadoRed;
import SmartGrid.Sesion;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Util;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Servidor FALSO para pruebas: implementa lo minimo de GestorSesion, ServicioEstadoRed y ServicioAnalitica
// en un solo adaptador (como el monolito). Guarda los proxies de los observadores y deja a la prueba
// disparar cambios con disparar(...). Filtra por zona igual que el servicio real.
// Usuarios: operador01..operador30 (clave = usuario, una zona cada uno, rotando) y analista01 (todas las zonas).
public class ServidorFalso implements AutoCloseable {

    public static final String[] ZONAS = {"Zona A", "Zona B", "Zona C", "Zona D"};

    private record Suscriptor(String token, ObservadorEstadoPrx prx) {
    }

    private final Communicator com;
    private final ObjectAdapter adaptador;
    private final Map<String, Sesion> sesiones = new ConcurrentHashMap<>();
    private final Map<String, EstadoTransformador> estados = new ConcurrentHashMap<>();
    private final List<Suscriptor> suscriptores = new ArrayList<>();
    private int contadorSesiones = 0;

    // endpoint, p. ej. "tcp -h 127.0.0.1 -p 0" (puerto libre) o "tcp -h 127.0.0.1 -p 11999"
    public ServidorFalso(String endpoint) {
        com = Util.initialize();
        adaptador = com.createObjectAdapterWithEndpoints("Falso", endpoint);
        adaptador.add(new SesionFalsa(), Util.stringToIdentity("GestorSesion"));
        adaptador.add(new EstadoFalso(), Util.stringToIdentity("ServicioEstadoRed"));
        adaptador.add(new AnaliticaFalsa(), Util.stringToIdentity("ServicioAnalitica"));
        adaptador.activate();
        // 2 transformadores por zona, todos Normal (zona A: T-101 y T-102 en MT-01, etc.)
        for (int z = 0; z < ZONAS.length; z++) {
            for (int k = 1; k <= 2; k++) {
                String id = "T-" + (z + 1) + "0" + k;
                estados.put(id, estado(id, "MT-0" + (z + 1), ZONAS[z], EstadoOperativo.Normal, "NORMAL", 1000, 0));
            }
        }
    }

    public static EstadoTransformador estado(String id, String circuito, String zona, EstadoOperativo e,
                                             String evento, long tsMedicion, long tsEmisionOrigen) {
        return new EstadoTransformador(id, circuito, zona, e, evento, tsMedicion, tsEmisionOrigen);
    }

    // "GestorSesion:tcp -h 127.0.0.1 -p 51234" y similares
    public String proxy(String identidad) {
        ObjectPrx p = adaptador.createProxy(Util.stringToIdentity(identidad));
        return p.toString();
    }

    public EstadoTransformador estadoActual(String id) {
        return estados.get(id);
    }

    public String[] idsTransformadores() {
        String[] ids = estados.keySet().toArray(new String[0]);
        Arrays.sort(ids);
        return ids;
    }

    public synchronized int cantidadSuscriptores() {
        return suscriptores.size();
    }

    // Cambia el estado y notifica (asincrono) a cada suscriptor solo con las zonas de su sesion.
    public void disparar(EstadoTransformador... cambios) {
        for (EstadoTransformador c : cambios) {
            estados.put(c.transformerId, c);
        }
        List<Suscriptor> copia;
        synchronized (this) {
            copia = new ArrayList<>(suscriptores);
        }
        for (Suscriptor s : copia) {
            Sesion sesion = sesiones.get(s.token());
            List<String> zonas = Arrays.asList(sesion.zonas);
            List<EstadoTransformador> mios = new ArrayList<>();
            for (EstadoTransformador c : cambios) {
                if (zonas.contains(c.zona)) {
                    mios.add(c);
                }
            }
            if (!mios.isEmpty()) {
                s.prx().estadoCambiadoAsync(mios.toArray(new EstadoTransformador[0]));
            }
        }
    }

    private EstadoTransformador[] foto(Sesion sesion) {
        List<String> zonas = Arrays.asList(sesion.zonas);
        List<EstadoTransformador> lista = new ArrayList<>();
        for (EstadoTransformador e : estados.values()) {
            if (zonas.contains(e.zona)) {
                lista.add(e);
            }
        }
        return lista.toArray(new EstadoTransformador[0]);
    }

    private Sesion sesionDe(Credencial c) throws AccesoDenegado {
        Sesion s = c == null ? null : sesiones.get(c.token);
        if (s == null) {
            throw new AccesoDenegado("Token invalido");
        }
        return s;
    }

    @Override
    public void close() {
        com.destroy();
    }

    // ---- servants ----

    private class SesionFalsa implements GestorSesion {
        @Override
        public Sesion iniciarSesion(String usuario, String clave, Current current) throws AccesoDenegado {
            if (!usuario.equals(clave)) {
                throw new AccesoDenegado("Credenciales invalidas");
            }
            Sesion s;
            if (usuario.equals("analista01")) {
                s = new Sesion("", usuario, Rol.Analista, ZONAS);
            } else if (usuario.matches("operador\\d\\d")) {
                int n = Integer.parseInt(usuario.substring(8));
                s = new Sesion("", usuario, Rol.Operador, new String[]{ZONAS[(n - 1) % ZONAS.length]});
            } else {
                throw new AccesoDenegado("Usuario desconocido");
            }
            synchronized (ServidorFalso.this) {
                s.token = "tok-" + (++contadorSesiones);
            }
            sesiones.put(s.token, s);
            return s;
        }

        @Override
        public void cerrarSesion(String token, Current current) {
            sesiones.remove(token);
        }
    }

    private class EstadoFalso implements ServicioEstadoRed {
        @Override
        public EstadoTransformador[] suscribir(Credencial c, ObservadorEstadoPrx obs, Current current) throws AccesoDenegado {
            Sesion s = sesionDe(c);
            // foto y alta de suscriptor bajo el mismo bloqueo (como pide la revision C4)
            synchronized (ServidorFalso.this) {
                suscriptores.add(new Suscriptor(c.token, obs));
                return foto(s);
            }
        }

        @Override
        public void cancelar(ObservadorEstadoPrx obs, Current current) {
            synchronized (ServidorFalso.this) {
                suscriptores.removeIf(s -> s.prx().ice_getIdentity().equals(obs.ice_getIdentity()));
            }
        }

        @Override
        public EstadoTransformador[] consultarEstado(Credencial c, Current current) throws AccesoDenegado {
            return foto(sesionDe(c));
        }
    }

    private class AnaliticaFalsa implements ServicioAnalitica {
        @Override
        public ResultadoAnalitica ejecutarBalanceAnual(Credencial c, ParametrosAnalitica p, Current current)
                throws AccesoDenegado, ErrorAmi {
            Sesion s = sesionDe(c);
            if (s.rol == Rol.Operador) {
                throw new AccesoDenegado("Solo analistas");
            }
            try {
                Thread.sleep(300);   // simula una llamada larga
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            List<BalanceCircuito> porCircuito = new ArrayList<>();
            for (int mes = p.mesDesde; mes <= p.mesHasta; mes++) {
                porCircuito.add(new BalanceCircuito("MT-01", mes, 1000.0, 960.0, 40.0, 4.0, 0));
                porCircuito.add(new BalanceCircuito("MT-02", mes, 2000.0, 1500.0, 500.0, 25.0, 1));
            }
            ResultadoAnalitica r = new ResultadoAnalitica();
            r.idCorrida = "falsa-1";
            r.implementacion = "servidor-falso";
            r.trabajadores = p.trabajadores;
            r.duracionMs = 300;
            r.porTransformador = new BalanceTransformador[0];
            r.porCircuito = porCircuito.toArray(new BalanceCircuito[0]);
            r.transformadoresCriticos = new String[]{"T-202"};
            r.circuitosCriticos = new String[]{"MT-02"};
            r.parametros = "";
            r.cargaMaquina = "";
            return r;
        }

        @Override
        public BalanceTransformador[] consultarBalance(Credencial c, String idCorrida, int mes, Current current)
                throws AccesoDenegado, ErrorAmi {
            sesionDe(c);
            return new BalanceTransformador[0];
        }
    }
}
