package ami.dist.eventos;
import ami.comun.ice.ArranqueServicio;
import java.util.concurrent.atomic.AtomicLong;

final class MetricasProcesador {
    final AtomicLong mensajesTomados=new AtomicLong(),lecturasPersistidas=new AtomicLong(),eventos=new AtomicLong(),
        eventosCriticosInsertados=new AtomicLong(),criticasDuplicadasDescartadas=new AtomicLong(),cambiosPublicados=new AtomicLong(),
        publicacionesFallidas=new AtomicLong(),lotesFallidos=new AtomicLong(),lecturasEnLotesFallidos=new AtomicLong(),
        lecturasNoGuardadas=new AtomicLong(),mensajesInvalidos=new AtomicLong(),erroresInesperados=new AtomicLong();
    void publicar(ArranqueServicio s) {
        s.metrica("mensajesTomados",mensajesTomados::get);s.metrica("lecturasPersistidas",lecturasPersistidas::get);
        s.metrica("eventos",eventos::get);s.metrica("eventosCriticosInsertados",eventosCriticosInsertados::get);
        s.metrica("criticasDuplicadasDescartadas",criticasDuplicadasDescartadas::get);s.metrica("cambiosPublicados",cambiosPublicados::get);
        s.metrica("publicacionesFallidas",publicacionesFallidas::get);s.metrica("lotesFallidos",lotesFallidos::get);
        s.metrica("lecturasEnLotesFallidos",lecturasEnLotesFallidos::get);s.metrica("lecturasNoGuardadas",lecturasNoGuardadas::get);
        s.metrica("mensajesInvalidos",mensajesInvalidos::get);s.metrica("erroresInesperados",erroresInesperados::get);
    }
}
