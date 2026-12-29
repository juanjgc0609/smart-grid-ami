package ami.dist.analitica;
import SmartGrid.*;
import ami.comun.ice.*;
import ami.comun.persistencia.RepositorioRemoto;
import ami.comun.analitica.*;
import java.nio.file.Path;
import java.util.Set;

public final class ServidorMaestro {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"analitica-maestro",Set.of("Ami.Dataset","Ami.Indice","Ami.MetodoEnergia","Ami.UmbralAltoRiesgoPct","Ami.MesesConsecutivosCritico","Ami.MesesPorTarea","Ami.ReintentosTarea","Ami.TimeoutAnaliticaSeg","Ami.VigilanteSeg","Ami.TimeoutTareaSeg","Ami.MaxReintentosTarea","Ami.ToleranciaKwh"));
        var s=new ArranqueServicio("analitica-maestro","Maestro",p);
        try {
            var maestro=new MaestroAnaliticaI();s.alApagar(maestro::close);maestro.metricas(s);
            // Master-Worker: vigilante que reasigna tareas sin resultado a tiempo
            var vigilante=new VigilanteTareas(maestro,p.getPropertyAsIntWithDefault("Ami.VigilanteSeg",5),p.getPropertyAsIntWithDefault("Ami.TimeoutTareaSeg",120),p.getPropertyAsIntWithDefault("Ami.MaxReintentosTarea",3));
            s.alApagar(vigilante::close);
            var callback=MaestroAnaliticaPrx.uncheckedCast(s.agregar(maestro,"MaestroAnalitica"));
            s.anunciar("MaestroAnalitica","MaestroAnalitica");
            var config=new ConfigAnalitica(Double.parseDouble(p.getPropertyWithDefault("Ami.UmbralAltoRiesgoPct","10.0")),p.getPropertyAsIntWithDefault("Ami.MesesConsecutivosCritico",3),MetodoEnergia.valueOf(p.getPropertyWithDefault("Ami.MetodoEnergia","ULTIMA_MENOS_ULTIMA_MES_ANTERIOR")));
            var dataset=Path.of(p.getPropertyWithDefault("Ami.Dataset","datos-muestra/m1"));
            var servicio=new ServicioAnaliticaI(maestro,callback,Localizador.desde(s.communicator(),"TrabajadorAnalitica",TrabajadorAnaliticaPrx::uncheckedCast),
                new RepositorioRemoto(Localizador.desde(s.communicator(),"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast)),
                dataset,Path.of(p.getPropertyWithDefault("Ami.Indice",dataset.resolve("indice").toString())),config,
                p.getPropertyAsIntWithDefault("Ami.MesesPorTarea",12),p.getPropertyAsIntWithDefault("Ami.TimeoutAnaliticaSeg",3600),p.getPropertyAsIntWithDefault("Ami.ReintentosTarea",0),Double.parseDouble(p.getPropertyWithDefault("Ami.ToleranciaKwh","1.0"))); // [PENDIENTE: calibrar]
            servicio.metricas(s);s.agregar(servicio,"ServicioAnalitica");s.anunciar("ServicioAnalitica.Interno","ServicioAnalitica");
            s.activar();s.esperarYApagar();
        } finally { s.close(); }
    }
}
