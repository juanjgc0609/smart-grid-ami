package ami.dist.ingesta;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import com.zeroc.Ice.LocalException;

/** Encolar puede haber surtido efecto aunque se pierda su respuesta: nunca reintenta esta llamada. */
final class Encolador {
    private final Localizador<ColaDatagramasPrx> cola;
    Encolador(Localizador<ColaDatagramasPrx> cola) { this.cola=cola; }
    void enviar(MensajeCola m) throws ErrorAmi {
        try { cola.invocarSinReintento(p->{p.encolar(m);return null;}); }
        catch(LocalException | ServicioNoDisponible e) { throw new ErrorAmi("cola no disponible"); }
    }
    void critica(String corrida,SenalCritica s) throws ErrorAmi {
        enviar(new MensajeCola(Prioridad.PrioridadAlta,corrida,s.idMensaje,new Lectura[]{s.lectura},System.currentTimeMillis()));
    }
}
