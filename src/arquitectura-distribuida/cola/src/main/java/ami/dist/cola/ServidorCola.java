package ami.dist.cola;
import ami.comun.ice.*;
import java.util.Set;

public final class ServidorCola {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"cola",Set.of("Ami.CapacidadAlta","Ami.CapacidadNormal","Ami.TomarBytesMax"));
        var s=new ArranqueServicio("cola","Cola",p);
        try {
            // [PENDIENTE: calibrar] capacidades y presupuesto.
            var cola=new ColaDatagramasI(p.getPropertyAsIntWithDefault("Ami.CapacidadAlta",1000),p.getPropertyAsIntWithDefault("Ami.CapacidadNormal",2000),p.getPropertyAsIntWithDefault("Ami.TomarBytesMax",524288));
            s.agregar(cola,"ColaDatagramas");s.anunciar("ColaDatagramas","ColaDatagramas");
            s.metrica("encoladosAlta",cola::encoladosAlta);s.metrica("encoladosNormal",cola::encoladosNormal);
            s.metrica("colaLlenaAlta",cola::colaLlenaAlta);s.metrica("colaLlenaNormal",cola::colaLlenaNormal);
            s.metrica("tomados",cola::tomados);s.metrica("profundidadAlta",cola::profundidadAlta);
            s.metrica("profundidadNormal",cola::profundidadNormal);s.metrica("profundidadMax",cola::profundidadMax);
            s.activar();s.esperarYApagar();
        } finally { s.close(); }
    }
}
