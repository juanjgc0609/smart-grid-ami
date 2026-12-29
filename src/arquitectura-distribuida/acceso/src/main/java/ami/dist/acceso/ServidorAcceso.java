package ami.dist.acceso;
import SmartGrid.*;
import ami.comun.ice.*;
import ami.comun.persistencia.RepositorioRemoto;
import ami.comun.seguridad.*;
import java.util.Set;

public final class ServidorAcceso {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"acceso",Set.of("Ami.SesionMinutos"));
        var s=new ArranqueServicio("acceso","Acceso",p);
        try {
            var repo=new RepositorioRemoto(Localizador.desde(s.communicator(),"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast));
            var sesiones=new GestorSesiones(repo,p.getPropertyAsIntWithDefault("Ami.SesionMinutos",30)*60000L,System::currentTimeMillis); // [PENDIENTE: calibrar]
            var accesos=new AdministradorAccesos(new ControlAcceso(sesiones));var gestor=new GestorSesionI(sesiones,accesos);
            s.agregar(gestor,"GestorSesion");s.anunciar("GestorSesion","GestorSesion");
            s.agregar(new ProxyAccesoEstadoRed(accesos,Localizador.desde(s.communicator(),"ServicioEstadoRed.Interno",ServicioEstadoRedPrx::uncheckedCast)),"ServicioEstadoRed");
            s.anunciar("ServicioEstadoRed","ServicioEstadoRed");
            s.agregar(new ProxyAccesoAnalitica(accesos,Localizador.desde(s.communicator(),"ServicioAnalitica.Interno",ServicioAnaliticaPrx::uncheckedCast)),"ServicioAnalitica");
            s.anunciar("ServicioAnalitica","ServicioAnalitica");
            // R14: Proxy de proteccion de la consulta externa. NO se anuncia en el registro: el tercero usa la direccion directa.
            s.agregar(new ProxyAccesoConsultaExterna(accesos,Localizador.desde(s.communicator(),"ConsultaExterna.Interno",ConsultaExternaPrx::uncheckedCast)),"ConsultaExterna");
            s.metrica("sesionesIniciadas",gestor::sesionesIniciadas);s.metrica("sesionesActivas",sesiones::sesionesActivas);
            s.metrica("accesosDenegados",accesos::accesosDenegados);s.metrica("llamadasDelegadas",accesos::llamadasDelegadas);
            s.activar();s.esperarYApagar();
        } finally { s.close(); }
    }
}
