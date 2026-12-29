package ami.comun.ice;

import SmartGrid.RegistroServicios;
import SmartGrid.ServicioNoDisponible;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectPrx;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Registro minimo para las pruebas: guarda un proxy por tipo y cuenta lo que le piden. */
public class RegistroFalso implements RegistroServicios {

    private final Map<String, ObjectPrx> porTipo = new ConcurrentHashMap<>();
    public final AtomicInteger localizaciones = new AtomicInteger();
    public final AtomicInteger registros = new AtomicInteger();
    public final List<String> retirados = new CopyOnWriteArrayList<>();      // "tipo/idInstancia"

    public void poner(String tipo, ObjectPrx proxy) {
        porTipo.put(tipo, proxy);
    }

    public ObjectPrx registrado(String tipo) {
        return porTipo.get(tipo);
    }

    @Override
    public void registrar(String tipo, String idInstancia, ObjectPrx servicio, Current current) {
        porTipo.put(tipo, servicio);
        registros.incrementAndGet();
    }

    @Override
    public void retirar(String tipo, String idInstancia, Current current) {
        retirados.add(tipo + "/" + idInstancia);
        porTipo.remove(tipo);
    }

    @Override
    public ObjectPrx localizar(String tipo, Current current) throws ServicioNoDisponible {
        localizaciones.incrementAndGet();
        ObjectPrx p = porTipo.get(tipo);
        if (p == null) {
            throw new ServicioNoDisponible("sin instancias de " + tipo);
        }
        return p;
    }

    @Override
    public ObjectPrx[] localizarTodos(String tipo, Current current) {
        ObjectPrx p = porTipo.get(tipo);
        List<ObjectPrx> lista = new ArrayList<>();
        if (p != null) {
            lista.add(p);
        }
        return lista.toArray(new ObjectPrx[0]);
    }
}
