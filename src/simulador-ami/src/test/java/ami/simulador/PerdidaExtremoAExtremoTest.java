package ami.simulador;

import static org.junit.jupiter.api.Assertions.*;
import SmartGrid.*;
import ami.comun.eventos.CodigosEvento;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.Util;
import com.zeroc.Ice.ObjectAdapter;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TCP real y topologia temporal: no depende de la muestra externa ni de PostgreSQL. */
class PerdidaExtremoAExtremoTest {
    private Map<String,String> propiedades(Path tmp, String proxy) throws Exception {
        Files.writeString(tmp.resolve("circuitos.csv"), "id,nombre,subestacion,zona,tension\nC-1,Circuito,S-1,Z-1,13.2\n");
        Files.writeString(tmp.resolve("transformadores.csv"), "id,circuito,macro,capacidad,lat,lon,barrio\nT-1,C-1,MEDIDA-CABECERA,50,0,0,Barrio\n");
        Files.writeString(tmp.resolve("medidores.csv"), "id,transformador,tipo,lat,lon,estrato\nSM-1,T-1,Residencial,0,0,2\nSM-2,T-1,Residencial,0,0,2\n");
        return new HashMap<>(Map.of("Simulador.Modo","sintetico","Dataset.Carpeta",tmp.toString(),
                "Ingesta.Proxy",proxy,"Resultados.Carpeta",tmp.toString(),"Simulador.IdCorrida","perdida",
                "Simulador.Hasta","2025-01-01 00:10:00","Simulador.Factor","3000","Simulador.ProbCritico","1"));
    }
    @Test void descarteYConfirmacionPerdidaTienenContadoresDistintosYTerminarEsIdempotente(@TempDir Path tmp) throws Exception {
        try (Communicator servidor = Util.initialize(); Communicator cliente = Util.initialize()) {
            AtomicInteger recibidas = new AtomicInteger(); AtomicInteger macrosInyectados = new AtomicInteger();
            ObjectAdapter a = servidor.createObjectAdapterWithEndpoints("PruebaPerdida","tcp -h 127.0.0.1 -p 0");
            a.add((Ingesta) (id,lote,current) -> {
                for (Lectura l : lote) {
                    recibidas.incrementAndGet();
                    if (l.meterId.equals("MEDIDA-CABECERA") && !l.codigoEvento.equals("NORMAL")) macrosInyectados.incrementAndGet();
                }
                return lote.length;
            },Util.stringToIdentity("Ingesta"));
            a.activate(); String proxy = a.createProxy(Util.stringToIdentity("Ingesta")).toString();
            var p=propiedades(tmp,proxy); p.put("Fallos.Perdida","0.5"); p.put("Fallos.PerderAck","1");
            var sim=Simulador.crear(ConfigSimulador.desde(p),cliente,new CodigosEvento());
            try { sim.ejecutar(); } finally { sim.terminar(); }
            double duracion=sim.registro().duracionSeg();
            String resumen=Files.readString(tmp.resolve("resumen_perdida.csv"));
            sim.terminar();
            assertEquals(resumen,Files.readString(tmp.resolve("resumen_perdida.csv")));
            assertEquals(duracion,sim.registro().duracionSeg());
            assertTrue(sim.registro().enviados() > 0);
            assertEquals(0,sim.registro().aceptados());
            assertTrue(sim.registro().perdidos()>0); assertTrue(sim.registro().sinConfirmar()>0);
            assertEquals(recibidas.get(),sim.registro().sinConfirmar());
            assertEquals(sim.registro().enviados(),sim.registro().perdidos()+sim.registro().sinConfirmar());
            assertEquals(0,sim.registro().throughputMedio()); assertTrue(Double.isNaN(sim.registro().latencias().p99));
            assertEquals(0,macrosInyectados.get());
            var criticas=Files.readAllLines(tmp.resolve("criticas_perdida.csv"));
            assertEquals(sim.registro().enviados() / 3 * 2 + 1,criticas.size());
            assertTrue(criticas.stream().anyMatch(f->f.contains("INYECTADO_ALEATORIO,PERDIDO_SEGURO")));
            assertTrue(criticas.stream().anyMatch(f->f.contains("INYECTADO_ALEATORIO,SIN_CONFIRMAR")));
        }
    }
    @Test void rechazaMedidorProgramadoInexistente(@TempDir Path tmp) throws Exception {
        try (Communicator c=Util.initialize()) {
            var p=propiedades(tmp,"Ingesta:tcp -h 127.0.0.1 -p 1");
            Path eventos=tmp.resolve("eventos.csv");
            Files.writeString(eventos,"segundo,meter_id,codigo_evento\n0,NO-EXISTE,LAST_GASP\n");
            p.put("Simulador.EventosProgramados",eventos.toString());
            assertTrue(assertThrows(IllegalArgumentException.class,()->Simulador.crear(ConfigSimulador.desde(p),c,new CodigosEvento())).getMessage().contains("medidor inexistente"));
        }
    }
}
