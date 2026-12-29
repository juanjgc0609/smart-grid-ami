package ami.web;

import SmartGrid.AccesoDenegado;
import SmartGrid.ErrorAmi;
import SmartGrid.ServicioNoDisponible;
import com.zeroc.Ice.LocalException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

// Traduce las excepciones del contrato Slice a codigos HTTP con un cuerpo JSON uniforme.
@RestControllerAdvice
public class ManejadorErrores {

    @ExceptionHandler(AccesoDenegado.class)
    public ResponseEntity<Dto.Error> denegado(AccesoDenegado e) {
        // Sin sesion web: 401 (el navegador vuelve al login). Con sesion pero sin permiso: 403.
        HttpStatus s = e.razon != null && e.razon.startsWith("Sesion web") ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN;
        return cuerpo(s, e.razon);
    }

    @ExceptionHandler(ServicioNoDisponible.class)
    public ResponseEntity<Dto.Error> noDisponible(ServicioNoDisponible e) {
        return cuerpo(HttpStatus.SERVICE_UNAVAILABLE, e.razon);
    }

    @ExceptionHandler(ErrorAmi.class)
    public ResponseEntity<Dto.Error> errorAmi(ErrorAmi e) {
        return cuerpo(HttpStatus.BAD_GATEWAY, e.razon);
    }

    @ExceptionHandler(LocalException.class)
    public ResponseEntity<Dto.Error> ice(LocalException e) {
        return cuerpo(HttpStatus.SERVICE_UNAVAILABLE, "Fallo de comunicacion ICE: " + e.getClass().getSimpleName());
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Dto.Error> peticion(Exception e) {
        String m = e instanceof IllegalArgumentException ? e.getMessage() : "Cuerpo JSON invalido";
        return cuerpo(HttpStatus.BAD_REQUEST, m);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Dto.Error> estado(ResponseStatusException e) {
        HttpStatus s = HttpStatus.valueOf(e.getStatusCode().value());
        return cuerpo(s, e.getReason());
    }

    private static ResponseEntity<Dto.Error> cuerpo(HttpStatus s, String mensaje) {
        return ResponseEntity.status(s).body(new Dto.Error(s.value(), s.getReasonPhrase(), mensaje));
    }
}
