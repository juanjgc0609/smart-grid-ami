package ami.dist.registro;

import ami.comun.ice.*;
import java.util.Set;

public final class ServidorRegistro {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"registro",Set.of("Ami.ExpiraSeg"));
        var s=new ArranqueServicio("registro","Registro",p);
        try {
            var registro=new RegistroServiciosI(p.getPropertyAsIntWithDefault("Ami.ExpiraSeg",30)*1000L,System::currentTimeMillis); // [PENDIENTE: calibrar]
            var purga=new PurgaVencidos(registro);
            s.alApagar(purga::close);
            s.agregar(registro,"RegistroServicios");
            s.metrica("registrados",registro::registrados);
            s.metrica("localizaciones",registro::localizaciones);
            s.metrica("noDisponibles",registro::noDisponibles);
            s.metrica("purgados",registro::purgados);
            s.activar(); s.esperarYApagar();
        } finally { s.close(); }
    }
}
