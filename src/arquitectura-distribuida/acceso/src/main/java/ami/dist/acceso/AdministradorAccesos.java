package ami.dist.acceso;
import SmartGrid.*;
import ami.comun.seguridad.ControlAcceso;
import java.util.concurrent.atomic.AtomicLong;

/** Autoriza sin usar nunca las zonas propuestas por el cliente. */
public final class AdministradorAccesos {
    private final ControlAcceso control;
    private final AtomicLong denegados=new AtomicLong(),delegadas=new AtomicLong();
    public AdministradorAccesos(ControlAcceso control) { this.control=control; }
    Credencial exigir(Credencial c,Rol rol) throws AccesoDenegado {
        try { return AsignadorZonas.desde(control.exigir(c,rol)); }
        catch(AccesoDenegado e) { denegar(e.razon);throw e; }
    }
    void denegar(String motivo) { denegados.incrementAndGet();System.err.println("[acceso] denegado: " + motivo); }
    void delegada() { delegadas.incrementAndGet(); }
    public long accesosDenegados() { return denegados.get(); }
    public long llamadasDelegadas() { return delegadas.get(); }
}
