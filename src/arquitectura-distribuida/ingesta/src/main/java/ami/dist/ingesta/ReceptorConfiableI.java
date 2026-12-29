package ami.dist.ingesta;
import SmartGrid.*;
import ami.comun.eventos.*;
import ami.comun.persistencia.*;
import com.zeroc.Ice.Current;
import java.util.*;

/** Confirma solo despues de la bandeja durable, aunque la cola este caida o llena. */
public final class ReceptorConfiableI implements ReceptorConfiable {
    private final RepositorioDatos repositorio;
    private final Encolador cola;
    private final CodigosEvento codigos;
    private final MetricasIngesta metricas;
    private final ExtractorCampos extractor=new ExtractorCampos();
    ReceptorConfiableI(RepositorioDatos repositorio,Encolador cola,CodigosEvento codigos,MetricasIngesta metricas) {
        this.repositorio=repositorio;this.cola=cola;this.codigos=codigos;this.metricas=metricas;
    }
    @Override public String[] entregar(String corrida,SenalCritica[] senales,Current c) throws ErrorAmi {
        if(senales==null) throw new ErrorAmi("senales nulas");
        metricas.criticasRecibidas.addAndGet(senales.length);
        var confirmar=new LinkedHashSet<String>();var validas=new LinkedHashMap<String,SenalCritica>();
        for(var s:senales) {
            if(s!=null && s.idMensaje!=null && !s.idMensaje.isBlank()) confirmar.add(s.idMensaje);
            if(valida(corrida,s)) validas.put(s.idMensaje,s);
            else { metricas.rechazadasInvalidas.incrementAndGet();System.err.println("[ingesta] senal critica invalida descartada"); }
        }
        Set<String> pendientes=new HashSet<>();
        if(!validas.isEmpty()) pendientes.addAll(Arrays.asList(repositorio.registrarEnBandeja(corrida,validas.values().toArray(SenalCritica[]::new))));
        for(var s:validas.values()) {
            if(!pendientes.contains(s.idMensaje)) { metricas.criticasYaProcesadas.incrementAndGet();continue; }
            try { cola.critica(corrida,s); }
            catch(ErrorAmi e) { System.err.println("[ingesta] critica durable pendiente de recuperar: " + e.razon); }
        }
        metricas.criticasConfirmadas.addAndGet(confirmar.size());return confirmar.toArray(String[]::new);
    }
    private boolean valida(String corrida,SenalCritica s) {
        return s!=null && s.origenId!=null && !s.origenId.isBlank() && !s.origenId.contains("|")
            && s.seq>0 && s.idMensaje!=null && s.idMensaje.equals(corrida+"-"+s.origenId+"-"+s.seq)
            && extractor.validar(s.lectura).valida && SerializadorLectura.motivoInvalido(s.lectura)==null
            && codigos.categoriaDe(s.lectura.codigoEvento).esCritico;
    }
}
