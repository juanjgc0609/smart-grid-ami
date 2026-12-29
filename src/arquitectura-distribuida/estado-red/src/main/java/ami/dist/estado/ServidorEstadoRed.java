package ami.dist.estado;
import SmartGrid.*;
import ami.comun.ice.*;
import ami.comun.estado.*;
import java.util.Set;

public final class ServidorEstadoRed {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"estado-red",Set.of("Ami.EsperaArranqueSeg"));
        var s=new ArranqueServicio("estado-red","EstadoRed",p);
        try {
            int esperaSeg=p.getPropertyAsIntWithDefault("Ami.EsperaArranqueSeg",30); // [PENDIENTE: calibrar]
            var repo=Localizador.desde(s.communicator(),"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast);
            var mapa=ConsultaTopologia.cargar(repo,esperaSeg);
            var pool=EntregadorEnPool.desde(p);s.alApagar(pool::cerrar);
            var tablero=new TableroEstado(pool);tablero.inicializar(TableroEstado.estadosIniciales(mapa));
            RecuperacionEstado.recuperar(tablero,()->repo.invocar(RepositorioDatosRedPrx::obtenerEstados),esperaSeg); // tolerancia a fallos
            var publicador=new PublicadorEstadoI(tablero);
            s.agregar(new ServicioEstadoRedI(tablero),"ServicioEstadoRed");s.anunciar("ServicioEstadoRed.Interno","ServicioEstadoRed");
            s.agregar(publicador,"PublicadorEstado");s.anunciar("PublicadorEstado","PublicadorEstado");
            s.metrica("observadores",tablero::cantidadObservadores);s.metrica("cambiosRecibidos",publicador::cambiosRecibidos);
            s.metrica("notificacionesEnviadas",pool::notificacionesEnviadas);s.metrica("notificacionesFallidas",pool::notificacionesFallidas);
            s.metrica("observadoresRetirados",pool::observadoresRetirados);s.activar();s.esperarYApagar();
        } finally { s.close(); }
    }
}
