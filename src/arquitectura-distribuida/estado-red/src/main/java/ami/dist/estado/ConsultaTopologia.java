package ami.dist.estado;
import SmartGrid.*;
import ami.comun.ice.Localizador;
import ami.comun.dominio.MapaTopologia;

public final class ConsultaTopologia {
    private ConsultaTopologia() { }
    public static MapaTopologia cargar(Localizador<RepositorioDatosRedPrx> repositorio,int esperaSeg) {
        long fin=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(Math.max(0,esperaSeg));
        do {
            try {
                var topologia=repositorio.invocar(RepositorioDatosRedPrx::obtenerTopologia);
                if(topologia.transformadores.length==0) throw new IllegalStateException("repositorio sin topologia");
                return new MapaTopologia(topologia);
            } catch(ErrorAmi | com.zeroc.Ice.LocalException e) {
                if(System.nanoTime()>=fin) throw new IllegalStateException("No se pudo cargar topologia",e);
                try { Thread.sleep(200); } catch(InterruptedException interrupcion) {
                    Thread.currentThread().interrupt();throw new IllegalStateException("arranque interrumpido",interrupcion);
                }
            }
        } while(true);
    }
}
