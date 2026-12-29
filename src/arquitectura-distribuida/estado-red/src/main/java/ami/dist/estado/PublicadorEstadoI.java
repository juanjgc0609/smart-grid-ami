package ami.dist.estado;
import SmartGrid.*;
import ami.comun.estado.TableroEstado;
import com.zeroc.Ice.Current;
import java.util.concurrent.atomic.AtomicLong;

public final class PublicadorEstadoI implements PublicadorEstado {
    private final TableroEstado tablero;
    private final AtomicLong cambios=new AtomicLong();
    public PublicadorEstadoI(TableroEstado tablero) { this.tablero=tablero; }
    @Override public void publicarCambios(EstadoTransformador[] estados,Current c) {
        tablero.publicar(estados);cambios.addAndGet(estados.length);
    }
    public long cambiosRecibidos() { return cambios.get(); }
}
