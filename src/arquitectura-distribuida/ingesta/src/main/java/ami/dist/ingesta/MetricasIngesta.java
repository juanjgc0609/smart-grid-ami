package ami.dist.ingesta;
import ami.comun.ice.ArranqueServicio;
import java.util.concurrent.atomic.AtomicLong;

final class MetricasIngesta {
    final AtomicLong lotes=new AtomicLong(),recibidas=new AtomicLong(),encoladas=new AtomicLong(),
        rechazadasInvalidas=new AtomicLong(),rechazadasColaLlena=new AtomicLong(),lotesFallidos=new AtomicLong(),
        lecturasEnLotesFallidos=new AtomicLong(),criticasRecibidas=new AtomicLong(),criticasConfirmadas=new AtomicLong(),
        criticasYaProcesadas=new AtomicLong(),criticasReencoladas=new AtomicLong(),criticasAbandonadas=new AtomicLong();
    void publicar(ArranqueServicio s) {
        s.metrica("lotes",lotes::get);s.metrica("recibidas",recibidas::get);s.metrica("encoladas",encoladas::get);
        s.metrica("rechazadasInvalidas",rechazadasInvalidas::get);s.metrica("rechazadasColaLlena",rechazadasColaLlena::get);
        s.metrica("lotesFallidos",lotesFallidos::get);s.metrica("lecturasEnLotesFallidos",lecturasEnLotesFallidos::get);
        s.metrica("criticasRecibidas",criticasRecibidas::get);s.metrica("criticasConfirmadas",criticasConfirmadas::get);
        s.metrica("criticasYaProcesadas",criticasYaProcesadas::get);s.metrica("criticasReencoladas",criticasReencoladas::get);
        s.metrica("criticasAbandonadas",criticasAbandonadas::get);
    }
}
