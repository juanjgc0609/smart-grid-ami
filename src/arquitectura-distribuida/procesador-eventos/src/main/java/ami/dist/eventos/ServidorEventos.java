package ami.dist.eventos;
import SmartGrid.*;
import ami.comun.ice.*;
import ami.comun.persistencia.*;
import ami.comun.eventos.*;
import ami.comun.dominio.MapaTopologia;
import java.util.Set;

public final class ServidorEventos {
    public static void main(String[] args) throws ErrorAmi {
        var p=ConfigServicio.cargar(args,"procesador-eventos",Set.of("Ami.Consumidores","Ami.TomarMaximo","Ami.TomarEsperaMs","Ami.VentanaNormalizacionMs","Ami.PublicarReintentoMs","Ami.EsperaArranqueSeg"));
        // guardarEventosCriticos es idempotent en Slice, pero repetirlo cambia su retorno.
        // El Localizador decide los reintentos seguros; desactivar los reintentos implicitos del runtime.
        p.setProperty("Ice.RetryIntervals","-1");
        var s=new ArranqueServicio("procesador-eventos","Procesador",p);
        try {
            var repo=new RepositorioRemoto(Localizador.desde(s.communicator(),"RepositorioDatosRed",RepositorioDatosRedPrx::uncheckedCast));
            int esperaSeg=p.getPropertyAsIntWithDefault("Ami.EsperaArranqueSeg",30); // [PENDIENTE: calibrar]
            var mapa=esperarTopologia(repo,esperaSeg);
            var eventos=new java.util.Properties();p.getPropertiesForPrefix("Eventos.").forEach(eventos::setProperty);var codigos=new CodigosEvento(eventos);
            var metricas=new MetricasProcesador();metricas.publicar(s);
            var publicador=new PublicadorCambios(repo,Localizador.desde(s.communicator(),"PublicadorEstado",PublicadorEstadoPrx::uncheckedCast),metricas,p.getPropertyAsIntWithDefault("Ami.PublicarReintentoMs",500)); // [PENDIENTE: calibrar]
            s.alApagar(publicador::close);
            var reglas=new ReglasEstado(mapa,codigos,p.getPropertyAsIntWithDefault("Ami.VentanaNormalizacionMs",300000));
            cargarReglas(reglas,repo,esperaSeg); // tolerancia a fallos: las reglas parten del ultimo estado guardado
            var consumidor=new ConsumidorCola(Localizador.desde(s.communicator(),"ColaDatagramas",ColaDatagramasPrx::uncheckedCast),repo,codigos,
                reglas,publicador,metricas,
                p.getPropertyAsIntWithDefault("Ami.Consumidores",2),p.getPropertyAsIntWithDefault("Ami.TomarMaximo",8),
                p.getPropertyAsIntWithDefault("Ami.TomarEsperaMs",200),p.getPropertyAsIntWithDefault("Ami.TimeoutLlamadaMs",2000)); // [PENDIENTE: calibrar]
            s.alApagar(consumidor::close);
            s.agregar(new GestorReportesCampoI(repo,reglas,publicador),"GestorReportesCampo");s.anunciar("GestorReportesCampo","GestorReportesCampo");
            s.activar();publicador.iniciar();consumidor.iniciar();s.esperarYApagar();
        } finally { s.close(); }
    }
    /** Carga en las reglas el estado guardado (con la misma espera que la topologia); si falla o no hay nada, arranca como antes. */
    static int cargarReglas(ReglasEstado reglas,RepositorioDatos repo,int esperaSeg) {
        long fin=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(Math.max(0,esperaSeg));
        while(true) {
            try {
                int n=reglas.cargar(repo.obtenerEstados());
                System.out.println("[procesador-eventos] reglas cargadas con "+n+" transformadores no normales");
                return n;
            } catch(ErrorAmi | com.zeroc.Ice.LocalException e) {
                if(System.nanoTime()>=fin) {
                    System.err.println("[procesador-eventos] no se pudo cargar el estado; las reglas arrancan vacias: "+e);
                    return 0;
                }
                try { Thread.sleep(200); } catch(InterruptedException i) { Thread.currentThread().interrupt();return 0; }
            }
        }
    }
    /** Igual que ConsultaTopologia (estado-red): espera a que el repositorio este arriba antes de rendirse. */
    private static MapaTopologia esperarTopologia(RepositorioRemoto repo,int esperaSeg) {
        long fin=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(Math.max(0,esperaSeg));
        while(true) {
            try { return new MapaTopologia(repo.obtenerTopologia()); }
            catch(ErrorAmi | com.zeroc.Ice.LocalException e) {
                if(System.nanoTime()>=fin) throw new IllegalStateException("No se pudo cargar topologia",e);
                try { Thread.sleep(200); } catch(InterruptedException i) { Thread.currentThread().interrupt();throw new IllegalStateException("arranque interrumpido",i); }
            }
        }
    }
}
