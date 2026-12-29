package ami.dist.ingesta;
import SmartGrid.*;
import ami.comun.ice.*;
import ami.comun.eventos.CodigosEvento;
import ami.comun.persistencia.RepositorioRemoto;
import java.util.Set;

public final class ServidorIngesta {
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"ingesta",Set.of("Ami.Recuperador","Ami.RecuperarSeg","Ami.RecuperarMaximo","Ami.LoteColaMax","Ami.RecuperarEsperaPasadas","Ami.RecuperarMaxIntentos","Ami.RecuperarTopeVentana"));
        var s=new ArranqueServicio("ingesta","Ingesta",p);
        try {
            var cola=new Encolador(Localizador.desde(s.communicator(),"ColaDatagramas",ColaDatagramasPrx::uncheckedCast));
            var repo=new RepositorioRemoto(Localizador.desde(s.communicator(),"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast));
            var eventos=new java.util.Properties();p.getPropertiesForPrefix("Eventos.").forEach(eventos::setProperty);
            var codigos=new CodigosEvento(eventos);var metricas=new MetricasIngesta();metricas.publicar(s);
            s.agregar(new ReceptorDatagramasI(cola,codigos,metricas,p.getPropertyAsIntWithDefault("Ami.LoteColaMax",500)),"Ingesta"); // [PENDIENTE: calibrar]
            s.agregar(new ReceptorConfiableI(repo,cola,codigos,metricas),"ReceptorConfiable");
            s.anunciar("Ingesta","Ingesta");s.anunciar("ReceptorConfiable","ReceptorConfiable");
            if(p.getPropertyAsIntWithDefault("Ami.Recuperador",0)!=0) {
                var recuperador=new RecuperadorInbox(repo,cola,metricas,p.getPropertyAsIntWithDefault("Ami.RecuperarMaximo",100),
                    p.getPropertyAsIntWithDefault("Ami.RecuperarEsperaPasadas",6),p.getPropertyAsIntWithDefault("Ami.RecuperarMaxIntentos",5),p.getPropertyAsIntWithDefault("Ami.RecuperarTopeVentana",2000));
                s.alApagar(() -> {
                    recuperador.close();
                    // las criticas que se rindio de reencolar quedan en la bandeja: se dejan a la vista al cerrar
                    var abandonadas=recuperador.idsAbandonados();
                    if(abandonadas.isEmpty()) System.out.println("[inbox] abandonada al cierre: ninguna");
                    for(var id:abandonadas) System.out.println("[inbox] abandonada al cierre: " + id);
                });
                recuperador.iniciar(p.getPropertyAsIntWithDefault("Ami.RecuperarSeg",5)); // [PENDIENTE: calibrar]
            }
            s.activar();s.esperarYApagar();
        } finally { s.close(); }
    }
}
