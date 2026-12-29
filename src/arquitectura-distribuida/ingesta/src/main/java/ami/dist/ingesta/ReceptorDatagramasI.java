package ami.dist.ingesta;
import SmartGrid.*;
import ami.comun.eventos.*;
import com.zeroc.Ice.Current;
import java.util.*;

/** Aceptar aqui significa encolar; la medida de persistencia pertenece al procesador/repositorio. */
public final class ReceptorDatagramasI implements Ingesta {
    private final ExtractorCampos extractor=new ExtractorCampos();
    private final CodigosEvento codigos;
    private final Encolador cola;
    private final MetricasIngesta metricas;
    private final int maximo;
    ReceptorDatagramasI(Encolador cola,CodigosEvento codigos,MetricasIngesta metricas,int maximo) {
        if(maximo<1) throw new IllegalArgumentException("Ami.LoteColaMax debe ser positivo");
        this.cola=cola;this.codigos=codigos;this.metricas=metricas;this.maximo=maximo;
    }
    @Override public int recibirLote(String corrida,Lectura[] lote,Current c) throws ErrorAmi {
        if(lote==null) throw new ErrorAmi("lote nulo");
        metricas.lotes.incrementAndGet();metricas.recibidas.addAndGet(lote.length);
        var alta=new ArrayList<Lectura>();var normal=new ArrayList<Lectura>();
        for(var l:lote) {
            if(!extractor.validar(l).valida) metricas.rechazadasInvalidas.incrementAndGet();
            else (codigos.categoriaDe(l.codigoEvento).esCritico?alta:normal).add(l);
        }
        int[] cuenta=new int[2]; // [0] encoladas, [1] rechazadas por cola llena (ya contadas aparte)
        try {
            enviar(corrida,alta,Prioridad.PrioridadAlta,cuenta);
            enviar(corrida,normal,Prioridad.PrioridadNormal,cuenta);
            return cuenta[0];
        } catch(ErrorAmi e) {
            // Solo las lecturas que no llegaron a la cola cuentan como fallidas. Se relanza el error: el simulador
            // trata el lote como no confirmado y si reenvia, las altas ya encoladas podrian duplicarse.
            int noEncoladas=alta.size()+normal.size()-cuenta[0]-cuenta[1];
            metricas.lotesFallidos.incrementAndGet();metricas.lecturasEnLotesFallidos.addAndGet(noEncoladas);throw e;
        }
    }
    private void enviar(String corrida,List<Lectura> lecturas,Prioridad prioridad,int[] cuenta) throws ErrorAmi {
        for(int i=0;i<lecturas.size();i+=maximo) {
            var parte=lecturas.subList(i,Math.min(lecturas.size(),i+maximo)).toArray(Lectura[]::new);
            try {
                cola.enviar(new MensajeCola(prioridad,corrida,"",parte,System.currentTimeMillis()));
                metricas.encoladas.addAndGet(parte.length);cuenta[0]+=parte.length;
            } catch(ColaLlena e) { metricas.rechazadasColaLlena.addAndGet(parte.length);cuenta[1]+=parte.length; }
        }
    }
}
