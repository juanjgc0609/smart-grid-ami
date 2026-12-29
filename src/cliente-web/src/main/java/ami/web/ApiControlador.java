package ami.web;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// API REST del navegador. Autenticacion: "Authorization: Bearer <token>" (el token lo da POST /api/sesion).
// Los eventos en tiempo real van por SSE en /api/eventos?token=... (EventSource no puede mandar cabeceras).
@RestController
@RequestMapping("/api")
public class ApiControlador {

    private final GestorSesiones gestor;
    private final ConexionIce ice;

    public ApiControlador(GestorSesiones gestor, ConexionIce ice) {
        this.gestor = gestor;
        this.ice = ice;
    }

    private SesionOperador sesion(String cabecera) throws AccesoDenegado {
        String token = cabecera != null && cabecera.startsWith("Bearer ") ? cabecera.substring(7).trim() : null;
        return gestor.exigir(token);
    }

    @GetMapping("/salud")
    public Map<String, Object> salud() {
        return Map.of("estado", "ok", "modo", ice.modo(), "sesiones", gestor.activas());
    }

    @PostMapping("/sesion")
    public Dto.SesionWeb iniciarSesion(@RequestBody Dto.Credenciales c) throws ErrorAmi {
        return gestor.iniciar(c.usuario(), c.clave()).comoDto();
    }

    @GetMapping("/sesion")
    public Dto.SesionWeb sesionActual(@RequestHeader(value = "Authorization", required = false) String auth)
            throws AccesoDenegado {
        return sesion(auth).comoDto();
    }

    @DeleteMapping("/sesion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cerrarSesion(@RequestHeader(value = "Authorization", required = false) String auth) {
        if (auth != null && auth.startsWith("Bearer ")) {
            gestor.cerrar(auth.substring(7).trim());
        }
    }

    @GetMapping("/estado")
    public Dto.Resumen estado(@RequestHeader(value = "Authorization", required = false) String auth)
            throws AccesoDenegado {
        return sesion(auth).resumen();
    }

    // Pide al servicio una foto nueva (lo mismo que "refrescar" en la consola)
    @PostMapping("/estado/refrescar")
    public Dto.Resumen refrescar(@RequestHeader(value = "Authorization", required = false) String auth)
            throws ErrorAmi {
        SesionOperador s = sesion(auth);
        s.refrescar();
        return s.resumen();
    }

    @GetMapping("/transformadores")
    public List<Dto.Transformador> transformadores(@RequestHeader(value = "Authorization", required = false) String auth,
                                                   @RequestParam(defaultValue = "") String filtro)
            throws AccesoDenegado {
        return Dto.Transformador.de(sesion(auth).modelo().transformadores(filtro));
    }

    @GetMapping("/alertas")
    public List<Dto.Transformador> alertas(@RequestHeader(value = "Authorization", required = false) String auth)
            throws AccesoDenegado {
        return Dto.Transformador.de(sesion(auth).modelo().ultimasAlertas());
    }

    @GetMapping(value = "/eventos", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter eventos(@RequestParam String token) throws AccesoDenegado {
        return gestor.exigir(token).abrirEventos();
    }

    @PostMapping("/analitica")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Dto.Trabajo lanzarBalance(@RequestHeader(value = "Authorization", required = false) String auth,
                                     @RequestBody Dto.Parametros p) throws ErrorAmi {
        return sesion(auth).lanzarBalance(p);
    }

    @GetMapping("/analitica")
    public List<Dto.Trabajo> trabajos(@RequestHeader(value = "Authorization", required = false) String auth)
            throws AccesoDenegado {
        return sesion(auth).trabajos();
    }

    @GetMapping("/analitica/{id}")
    public Dto.Trabajo trabajo(@RequestHeader(value = "Authorization", required = false) String auth,
                               @PathVariable String id) throws AccesoDenegado {
        Dto.Trabajo t = sesion(auth).trabajo(id);
        if (t == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No existe el trabajo " + id);
        }
        return t;
    }

    // Balance guardado de una corrida anterior (R7, consulta): mes <= 0 = todos los meses
    @GetMapping("/analitica/corridas/{idCorrida}/balance")
    public List<Dto.BalanceTrf> balance(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @PathVariable String idCorrida, @RequestParam(defaultValue = "0") int mes)
            throws ErrorAmi {
        return sesion(auth).consultarBalance(idCorrida, mes);
    }
}
