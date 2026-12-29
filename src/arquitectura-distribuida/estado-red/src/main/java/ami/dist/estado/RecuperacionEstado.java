package ami.dist.estado;
import SmartGrid.*;
import ami.comun.estado.TableroEstado;

/** Tolerancia a fallos: al reiniciar, estado-red recupera del repositorio el ultimo estado guardado. */
public final class RecuperacionEstado {
    /** Pide los estados guardados (puede fallar con ErrorAmi o excepcion local de ICE). */
    public interface Fuente { EstadoTransformador[] obtener() throws ErrorAmi; }

    private RecuperacionEstado() { }

    /** Reintenta hasta esperaSeg; si no se logra o no hay nada, el tablero queda con la topologia. Devuelve cuantos restauro. */
    public static int recuperar(TableroEstado tablero,Fuente fuente,int esperaSeg) {
        long fin=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(Math.max(0,esperaSeg));
        do {
            try {
                int n=tablero.restaurar(fuente.obtener());
                if(n>0) System.out.println("[estado-red] estado recuperado: "+n+" transformadores");
                else System.out.println("[estado-red] sin estado guardado; se arranca desde la topologia");
                return n;
            } catch(ErrorAmi | com.zeroc.Ice.LocalException e) {
                if(System.nanoTime()>=fin) {
                    System.err.println("[estado-red] no se pudo recuperar el estado; se arranca desde la topologia: "+e);
                    return 0;
                }
                try { Thread.sleep(200); } catch(InterruptedException i) { Thread.currentThread().interrupt();return 0; }
            }
        } while(true);
    }
}
