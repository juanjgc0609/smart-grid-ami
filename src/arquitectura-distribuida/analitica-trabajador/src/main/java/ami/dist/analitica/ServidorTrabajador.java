package ami.dist.analitica;
import ami.comun.ice.*;
import ami.comun.dataset.ArchivosDataset;
import java.nio.file.Path;
import java.util.Set;

public final class ServidorTrabajador {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"analitica-trabajador",Set.of("Ami.Dataset","Ami.HilosTrabajador","Ami.EsperaReintentoMs","Ami.MaxFallosPedir","Ami.MaxVaciosSeguidos"));
        p.setProperty("Ice.RetryIntervals","-1"); // pedirTareas asigna y no debe repetirse tras un ACK perdido
        var s=new ArranqueServicio("analitica-trabajador","Trabajador",p);
        try {
            String id=p.getPropertyWithDefault("Ami.IdInstancia","trabajador-"+java.util.UUID.randomUUID());
            var worker=new TrabajadorAnaliticaI(id,Path.of(p.getPropertyWithDefault("Ami.Dataset","datos-muestra/m1")).resolve(ArchivosDataset.TELEMETRIA),
                p.getPropertyAsIntWithDefault("Ami.HilosTrabajador",1),p.getPropertyAsIntWithDefault("Ami.TimeoutLlamadaMs",2000), // [PENDIENTE: calibrar]
                p.getPropertyAsIntWithDefault("Ami.EsperaReintentoMs",500),p.getPropertyAsIntWithDefault("Ami.MaxFallosPedir",20),p.getPropertyAsIntWithDefault("Ami.MaxVaciosSeguidos",0));
            s.alApagar(worker::close);worker.metricas(s);s.agregar(worker,"TrabajadorAnalitica");s.anunciar("TrabajadorAnalitica","TrabajadorAnalitica");
            s.activar();s.esperarYApagar();
        } finally { s.close(); }
    }
}
