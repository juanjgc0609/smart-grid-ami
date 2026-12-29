package ami.dist.registro;

import SmartGrid.*;
import com.zeroc.Ice.Current;
import com.zeroc.Ice.ObjectPrx;
import java.util.*;
import java.util.function.LongSupplier;

/** Broker en memoria. El candado solo protege mapas; nunca se invocan los proxies guardados. */
public final class RegistroServiciosI implements RegistroServicios {
    private record Entrada(ObjectPrx proxy, long latido) { }
    private static final class Tipo {
        final LinkedHashMap<String, Entrada> instancias = new LinkedHashMap<>();
        long turno;
    }
    private final Map<String, Tipo> tipos = new HashMap<>();
    private final LongSupplier reloj;
    private final long expiraMs;
    private long localizaciones, noDisponibles, purgados;

    public RegistroServiciosI(long expiraMs, LongSupplier reloj) {
        if (expiraMs < 0) throw new IllegalArgumentException("Ami.ExpiraSeg debe ser >= 0");
        this.expiraMs=expiraMs; this.reloj=reloj;
    }
    @Override public synchronized void registrar(String tipo,String id,ObjectPrx proxy,Current c) {
        if (tipo == null || tipo.isBlank() || id == null || id.isBlank() || proxy == null)
            throw new IllegalArgumentException("Registro: tipo, instancia y proxy obligatorios");
        tipos.computeIfAbsent(tipo,k->new Tipo()).instancias.put(id,new Entrada(proxy,reloj.getAsLong()));
    }
    @Override public synchronized void retirar(String tipo,String id,Current c) {
        Tipo t=tipos.get(tipo);
        if(t!=null) { t.instancias.remove(id); if(t.instancias.isEmpty()) tipos.remove(tipo); }
    }
    @Override public synchronized ObjectPrx localizar(String tipo,Current c) throws ServicioNoDisponible {
        purgar(); localizaciones++;
        Tipo t=tipos.get(tipo);
        if(t==null || t.instancias.isEmpty()) { noDisponibles++; throw new ServicioNoDisponible("sin instancias de " + tipo); }
        var entradas=new ArrayList<>(t.instancias.values());
        return entradas.get((int)Math.floorMod(t.turno++, (long)entradas.size())).proxy();
    }
    @Override public synchronized ObjectPrx[] localizarTodos(String tipo,Current c) {
        purgar(); localizaciones++;
        Tipo t=tipos.get(tipo);
        return t==null ? new ObjectPrx[0] : t.instancias.values().stream().map(Entrada::proxy).toArray(ObjectPrx[]::new);
    }
    public synchronized void purgar() {
        if(expiraMs==0) return;
        long ahora=reloj.getAsLong();
        var iter=tipos.values().iterator();
        while(iter.hasNext()) {
            Tipo t=iter.next(); int antes=t.instancias.size();
            t.instancias.values().removeIf(e->ahora-e.latido()>=expiraMs);
            purgados+=antes-t.instancias.size();
            if(t.instancias.isEmpty()) iter.remove();
        }
    }
    public synchronized long registrados() { return tipos.values().stream().mapToLong(t->t.instancias.size()).sum(); }
    public synchronized long localizaciones() { return localizaciones; }
    public synchronized long noDisponibles() { return noDisponibles; }
    public synchronized long purgados() { return purgados; }
}
