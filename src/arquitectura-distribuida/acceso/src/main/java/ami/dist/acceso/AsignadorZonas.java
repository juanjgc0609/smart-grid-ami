package ami.dist.acceso;
import SmartGrid.Credencial;
import SmartGrid.Sesion;
public final class AsignadorZonas {
    private AsignadorZonas() { }
    static Credencial desde(Sesion sesion) { return new Credencial(sesion.token,sesion.zonas.clone()); }
}
