package ami.dist.acceso;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.LocalException;

public final class ProxyAccesoAnalitica implements ServicioAnalitica {
    private final AdministradorAccesos accesos;
    private final Localizador<ServicioAnaliticaPrx> analitica;
    public ProxyAccesoAnalitica(AdministradorAccesos accesos,Localizador<ServicioAnaliticaPrx> analitica) { this.accesos=accesos;this.analitica=analitica; }
    @Override public ResultadoAnalitica ejecutarBalanceAnual(Credencial c,ParametrosAnalitica parametros,Current actual) throws ErrorAmi {
        var interna=accesos.exigir(c,Rol.Analista);
        try { accesos.delegada();return analitica.invocarSinTimeoutSinReintento(p->p.ejecutarBalanceAnual(interna,parametros)); }
        catch(LocalException e) { throw new ErrorAmi("analitica no disponible"); }
    }
    @Override public BalanceTransformador[] consultarBalance(Credencial c,String corrida,int mes,Current actual) throws ErrorAmi {
        var interna=accesos.exigir(c,Rol.Analista);
        try { accesos.delegada();return analitica.invocar(p->p.consultarBalance(interna,corrida,mes)); }
        catch(LocalException e) { throw new ErrorAmi("analitica no disponible"); }
    }
}
