package ami.comun.dominio;

import SmartGrid.Circuito;
import SmartGrid.Medidor;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Busquedas sobre la topologia (transformador -> circuito -> zona, medidores, macromedidor).
 * Envuelve la SmartGrid.Topologia generada por Slice; no duplica sus clases.
 * Ids desconocidos: los metodos de texto devuelven null y medidoresDe devuelve lista vacia.
 */
public final class MapaTopologia {
    private final Topologia topologia;
    private final Map<String, Circuito> circuitos = new LinkedHashMap<>();
    private final Map<String, Transformador> transformadores = new LinkedHashMap<>();
    private final Map<String, List<String>> medidoresPorTransformador = new HashMap<>();
    private final Map<String, String> transformadorPorDispositivo = new HashMap<>();

    public MapaTopologia(Topologia topologia) {
        this.topologia = topologia;
        for (Circuito c : topologia.circuitos) {
            circuitos.put(c.circuitId, c);
        }
        for (Transformador t : topologia.transformadores) {
            transformadores.put(t.transformerId, t);
            transformadorPorDispositivo.put(t.macromedidorId, t.transformerId);
        }
        for (Medidor m : topologia.medidores) {
            medidoresPorTransformador.computeIfAbsent(m.transformerId, k -> new ArrayList<>()).add(m.meterId);
            transformadorPorDispositivo.put(m.meterId, m.transformerId);
        }
    }

    public Topologia topologia() {
        return topologia;
    }

    public String circuitoDe(String transformerId) {
        Transformador t = transformadores.get(transformerId);
        return t == null ? null : t.circuitId;
    }

    public String zonaDe(String transformerId) {
        String circuito = circuitoDe(transformerId);
        Circuito c = circuito == null ? null : circuitos.get(circuito);
        return c == null ? null : c.zona;
    }

    /** Ids de los medidores (SM-xxxx) del transformador, sin el macromedidor. */
    public List<String> medidoresDe(String transformerId) {
        List<String> lista = medidoresPorTransformador.get(transformerId);
        return lista == null ? Collections.emptyList() : Collections.unmodifiableList(lista);
    }

    public String macroDe(String transformerId) {
        Transformador t = transformadores.get(transformerId);
        return t == null ? null : t.macromedidorId;
    }

    /** Transformador al que pertenece un medidor o un macromedidor; null si no existe. */
    public String transformadorDeDispositivo(String dispositivoId) {
        return transformadorPorDispositivo.get(dispositivoId);
    }

    /** Ids de todos los transformadores, en el orden del archivo. */
    public List<String> transformadores() {
        return new ArrayList<>(transformadores.keySet());
    }

    public boolean existeTransformador(String transformerId) {
        return transformadores.containsKey(transformerId);
    }

    /** Zonas distintas, en el orden de aparicion. */
    public List<String> zonas() {
        LinkedHashSet<String> zonas = new LinkedHashSet<>();
        for (Circuito c : topologia.circuitos) {
            zonas.add(c.zona);
        }
        return new ArrayList<>(zonas);
    }

    public List<String> transformadoresDeCircuito(String circuitId) {
        List<String> lista = new ArrayList<>();
        for (Transformador t : topologia.transformadores) {
            if (t.circuitId.equals(circuitId)) {
                lista.add(t.transformerId);
            }
        }
        return lista;
    }
}
