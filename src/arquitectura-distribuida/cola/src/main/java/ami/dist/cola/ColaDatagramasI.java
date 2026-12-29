package ami.dist.cola;

import SmartGrid.*;
import com.zeroc.Ice.Current;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Dos carriles no durables. Solo espera tomar; las operaciones sobre las colas son no bloqueantes. */
public final class ColaDatagramasI implements ColaDatagramas {
    private final ArrayBlockingQueue<MensajeCola> alta, normal;
    private final long bytesMax;
    private long encoladosAlta,encoladosNormal,llenaAlta,llenaNormal,tomados,profundidadMax;
    public ColaDatagramasI(int capacidadAlta,int capacidadNormal,long bytesMax) {
        if(capacidadAlta<1 || capacidadNormal<1 || bytesMax<512) throw new IllegalArgumentException("Capacidades positivas y Ami.TomarBytesMax >= 512");
        alta=new ArrayBlockingQueue<>(capacidadAlta); normal=new ArrayBlockingQueue<>(capacidadNormal);this.bytesMax=bytesMax;
    }
    private static long cadena(String s) { return s==null? 5 : 5L+s.getBytes(StandardCharsets.UTF_8).length; }
    /** Estimacion conservadora de Slice: longitudes UTF-8, campos numericos y margen por mensaje. */
    static long bytes(MensajeCola m) {
        long b=128+cadena(m.idCorrida)+cadena(m.idMensaje);
        if(m.lecturas!=null) for(Lectura l:m.lecturas) b+=64+cadena(l.meterId)+cadena(l.transformerId)+cadena(l.codigoEvento);
        return b;
    }
    @Override public synchronized void encolar(MensajeCola m,Current c) throws ColaLlena {
        if(m==null || m.lecturas==null || Arrays.stream(m.lecturas).anyMatch(Objects::isNull)) // encolar solo declara ColaLlena en el Slice (no se cambia): se reutiliza para "mensaje invalido".
            throw new ColaLlena("mensaje invalido");
        boolean esAlta=m.prioridad==Prioridad.PrioridadAlta;
        var cola=esAlta?alta:normal;
        // Rechazar un mensaje que nunca cabria en tomar evita bloquear la cabecera indefinidamente.
        if(bytes(m)+128>bytesMax || !cola.offer(m)) {
            if(esAlta) llenaAlta++; else llenaNormal++;
            throw new ColaLlena("carril lleno o mensaje excede Ami.TomarBytesMax");
        }
        if(esAlta) encoladosAlta++;else encoladosNormal++;
        profundidadMax=Math.max(profundidadMax,alta.size()+normal.size());notifyAll();
    }
    @Override public synchronized MensajeCola[] tomar(int maximo,int esperaMs,Current c) {
        if(maximo<=0) return new MensajeCola[0];
        long limite=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.max(0,esperaMs));
        while(alta.isEmpty() && normal.isEmpty()) {
            long falta=limite-System.nanoTime(); if(falta<=0) return new MensajeCola[0];
            try { TimeUnit.NANOSECONDS.timedWait(this,falta); }
            catch(InterruptedException e) { Thread.currentThread().interrupt();return new MensajeCola[0]; }
        }
        var salida=new ArrayList<MensajeCola>();long usados=128;
        while(salida.size()<maximo) {
            var cola=alta.isEmpty()?normal:alta;var m=cola.peek();
            if(m==null || usados+bytes(m)>bytesMax) break;
            salida.add(cola.poll()); usados+=bytes(m);
        }
        tomados+=salida.size();return salida.toArray(MensajeCola[]::new);
    }
    @Override public synchronized int profundidad(Current c) { return alta.size()+normal.size(); }
    public synchronized long profundidadAlta() { return alta.size(); }
    public synchronized long profundidadNormal() { return normal.size(); }
    public synchronized long profundidadMax() { return profundidadMax; }
    public synchronized long encoladosAlta() { return encoladosAlta; }
    public synchronized long encoladosNormal() { return encoladosNormal; }
    public synchronized long colaLlenaAlta() { return llenaAlta; }
    public synchronized long colaLlenaNormal() { return llenaNormal; }
    public synchronized long tomados() { return tomados; }
}
