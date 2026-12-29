package ami.web;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import SmartGrid.EstadoTransformador;
import SmartGrid.ParametrosAnalitica;
import SmartGrid.Rol;
import SmartGrid.Sesion;
import ami.cliente.modelo.ModeloRed;
import ami.cliente.modelo.OyenteModelo;
import ami.cliente.red.ServiciosOperador;
import ami.cliente.red.VigilanteSuscripcion;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// Una sesion del navegador. Hace lo mismo que ControladorOperador en la consola, pero sin comandos de texto:
// modelo propio (ModeloRed), conexion propia (ConexionServicios, con su ObservadorEstado registrado por ICE) y
// vigilante de la suscripcion. Como OyenteModelo recibe las alertas del modelo y las reenvia por SSE.
public class SesionOperador implements OyenteModelo {

    private static final int MAX_TRABAJOS = 10;

    private final String token;
    private final ModeloRed modelo;
    private final ServiciosOperador servicios;
    private final Executor envios;          // un hilo: los SSE no se escriben desde el hilo de ICE
    private final String modo;
    private final Object candado = new Object();
    private final List<SseEmitter> emisores = new CopyOnWriteArrayList<>();
    private final Map<String, Dto.Trabajo> trabajos = new LinkedHashMap<>();
    private final AtomicLong ultimoUso = new AtomicLong(System.currentTimeMillis());
    private volatile Sesion sesion;
    private volatile VigilanteSuscripcion vigilante;
    private volatile ScheduledFuture<?> revision;
    private volatile boolean conectado = true;
    private volatile String aviso = "";
    private volatile long ultimoEmitido = -1;   // cambiosAplicados + resuscripciones del ultimo resumen enviado

    public SesionOperador(String token, ModeloRed modelo, ServiciosOperador servicios, Executor envios, String modo) {
        this.token = token;
        this.modelo = modelo;
        this.servicios = servicios;
        this.envios = envios;
        this.modo = modo;
        modelo.agregarOyente(this);
    }

    public String token() {
        return token;
    }

    public ModeloRed modelo() {
        return modelo;
    }

    public Sesion sesion() {
        return sesion;
    }

    public void tocar() {
        ultimoUso.set(System.currentTimeMillis());
    }

    public long ultimoUso() {
        return ultimoUso.get();
    }

    public boolean tieneEmisores() {
        return !emisores.isEmpty();
    }

    // Inicia sesion en el servicio, se suscribe (foto inicial) y prepara el vigilante con estas credenciales.
    public Sesion iniciar(String usuario, String clave) throws ErrorAmi {
        synchronized (candado) {
            Sesion s = servicios.iniciarSesion(usuario, clave);
            sesion = s;
            try {
                modelo.aplicarFoto(servicios.suscribir());
            } catch (ErrorAmi | RuntimeException e) {
                servicios.cerrar();
                sesion = null;
                throw e;
            }
            vigilante = new VigilanteSuscripcion(servicios, modelo, usuario, clave, this::perdida, this::reconectada);
            return s;
        }
    }

    public void programarRevision(ScheduledFuture<?> tarea) {
        revision = tarea;
    }

    // La llama el planificador cada Cliente.VigilanciaSeg segundos.
    public void revisar() {
        synchronized (candado) {
            VigilanteSuscripcion v = vigilante;
            if (v != null) {
                v.revisar();
            }
        }
    }

    private void perdida(String texto) {
        conectado = false;
        aviso = texto;
        emitir("aviso", new Dto.Aviso("error", texto, System.currentTimeMillis()));
    }

    private void reconectada(String texto) {
        conectado = true;
        aviso = "";
        emitir("aviso", new Dto.Aviso("info", texto, System.currentTimeMillis()));
    }

    public void refrescar() throws ErrorAmi {
        synchronized (candado) {
            exigirSesion();
            modelo.aplicarFoto(servicios.consultarEstado());
        }
    }

    public Dto.Resumen resumen() {
        return new Dto.Resumen(modelo.hayFoto(), modelo.cantidad(), Dto.nombres(modelo.contadores()),
                modelo.resumenPorCircuito().stream().map(Dto.Circuito::de).toList(), modelo.cambiosAplicados(),
                conectado, aviso);
    }

    // Lo llama el planificador (cada segundo): envia el resumen solo si el modelo cambio desde el ultimo envio.
    public void emitirResumenSiCambio() {
        if (emisores.isEmpty()) {
            return;
        }
        long marca = modelo.cambiosAplicados() + modelo.resuscripciones() + modelo.fotosRecibidas();
        if (marca != ultimoEmitido) {
            ultimoEmitido = marca;
            emitir("resumen", resumen());
        }
    }

    public SseEmitter abrirEventos() {
        SseEmitter e = new SseEmitter(0L);   // sin timeout: la conexion vive mientras el navegador la mantenga
        e.onCompletion(() -> emisores.remove(e));
        e.onTimeout(() -> emisores.remove(e));
        e.onError(t -> emisores.remove(e));
        emisores.add(e);
        ultimoEmitido = -1;                  // el nuevo emisor recibe el resumen en el siguiente ciclo
        return e;
    }

    public void emitir(String nombre, Object dato) {
        if (emisores.isEmpty()) {
            return;
        }
        envios.execute(() -> {
            for (SseEmitter e : emisores) {
                try {
                    e.send(SseEmitter.event().name(nombre).data(dato));
                } catch (IOException | IllegalStateException ex) {
                    emisores.remove(e);
                }
            }
        });
    }

    // ---- OyenteModelo (se invoca desde el hilo de ICE: solo encola) ----

    @Override
    public void fotoAplicada(int transformadores) {
        ultimoEmitido = -1;
    }

    @Override
    public void alertaNueva(EstadoTransformador alerta) {
        emitir("alerta", Dto.Transformador.de(alerta));
    }

    // ---- analitica (R7) ----

    public Dto.Trabajo lanzarBalance(Dto.Parametros p) throws ErrorAmi {
        exigirSesion();
        if (sesion.rol == Rol.Operador) {   // cortesia; el servicio (Proxy de acceso) es quien decide
            throw new AccesoDenegado("El balance anual es solo para analistas y administradores");
        }
        if (p.mesDesde() < 1 || p.mesHasta() > 12 || p.mesDesde() > p.mesHasta()) {
            throw new IllegalArgumentException("Meses validos: 1 a 12 y mesDesde <= mesHasta");
        }
        if (p.trabajadores() < 0 || p.trabajadores() > 64) {
            throw new IllegalArgumentException("Trabajadores: 0 (lo decide el servicio) a 64");
        }
        List<String> trf = p.transformadores() == null ? List.of() : p.transformadores();
        Dto.Parametros normal = new Dto.Parametros(p.mesDesde(), p.mesHasta(), p.trabajadores(), trf);
        String id = UUID.randomUUID().toString().substring(0, 8);
        long inicio = System.currentTimeMillis();
        Dto.Trabajo enCurso = new Dto.Trabajo(id, "EN_CURSO", normal, inicio, 0, null, null);
        guardar(enCurso);
        ParametrosAnalitica pa = new ParametrosAnalitica(p.mesDesde(), p.mesHasta(), trf.toArray(new String[0]),
                p.trabajadores());
        servicios.ejecutarBalanceAnual(pa).whenComplete((r, error) -> {
            Dto.Trabajo fin;
            if (error == null) {
                fin = new Dto.Trabajo(id, "TERMINADO", normal, inicio, System.currentTimeMillis(), null,
                        Dto.Resultado.de(r));
            } else {
                Throwable c = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                String texto = c instanceof ErrorAmi e ? e.razon : String.valueOf(c);
                fin = new Dto.Trabajo(id, "FALLIDO", normal, inicio, System.currentTimeMillis(), texto, null);
            }
            guardar(fin);
            emitir("analitica", sinDetalle(fin));
        });
        return enCurso;
    }

    private void guardar(Dto.Trabajo t) {
        synchronized (trabajos) {
            trabajos.put(t.id(), t);
            while (trabajos.size() > MAX_TRABAJOS) {
                trabajos.remove(trabajos.keySet().iterator().next());
            }
        }
    }

    public List<Dto.Trabajo> trabajos() {
        synchronized (trabajos) {
            List<Dto.Trabajo> lista = new ArrayList<>();
            for (Dto.Trabajo t : trabajos.values()) {
                lista.add(0, sinDetalle(t));
            }
            return lista;
        }
    }

    public Dto.Trabajo trabajo(String id) {
        synchronized (trabajos) {
            return trabajos.get(id);
        }
    }

    private static Dto.Trabajo sinDetalle(Dto.Trabajo t) {
        return new Dto.Trabajo(t.id(), t.estado(), t.parametros(), t.inicio(), t.fin(), t.error(), null);
    }

    public List<Dto.BalanceTrf> consultarBalance(String idCorrida, int mes) throws ErrorAmi {
        exigirSesion();
        return Dto.BalanceTrf.de(servicios.consultarBalance(idCorrida, mes));
    }

    private void exigirSesion() throws AccesoDenegado {
        if (sesion == null) {
            throw new AccesoDenegado("Sesion cerrada");
        }
    }

    public Dto.SesionWeb comoDto() {
        return Dto.SesionWeb.de(token, sesion, modo);
    }

    // Cierre ordenado: primero el vigilante (que no vuelva a iniciar sesion), luego la suscripcion y la sesion.
    public void cerrar() {
        VigilanteSuscripcion v = vigilante;
        if (v != null) {
            v.detener();
        }
        ScheduledFuture<?> r = revision;
        if (r != null) {
            r.cancel(false);
        }
        synchronized (candado) {
            vigilante = null;
            servicios.cerrar();
            sesion = null;
        }
        for (SseEmitter e : emisores) {
            try {
                e.complete();
            } catch (RuntimeException ex) {
                // ya cerrado
            }
        }
        emisores.clear();
    }
}
