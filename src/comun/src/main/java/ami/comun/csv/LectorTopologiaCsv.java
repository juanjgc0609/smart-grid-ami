package ami.comun.csv;

import SmartGrid.Circuito;
import SmartGrid.Medidor;
import SmartGrid.Topologia;
import SmartGrid.Transformador;
import ami.comun.dataset.ArchivosDataset;
import java.nio.file.Path;
import java.util.List;

/** Lee circuitos.csv, transformadores.csv y medidores.csv de una carpeta y arma la SmartGrid.Topologia. */
public final class LectorTopologiaCsv {
    private LectorTopologiaCsv() { }

    public static Topologia leer(Path carpeta) {
        List<Csv.Fila> circ = Csv.leer(carpeta.resolve(ArchivosDataset.CIRCUITOS), 5);
        List<Csv.Fila> trafo = Csv.leer(carpeta.resolve(ArchivosDataset.TRANSFORMADORES), 7);
        List<Csv.Fila> medi = Csv.leer(carpeta.resolve(ArchivosDataset.MEDIDORES), 6);

        Circuito[] circuitos = new Circuito[circ.size()];
        for (int i = 0; i < circuitos.length; i++) {
            Csv.Fila f = circ.get(i);
            // circuit_id,nombre,subestacion_id,zona,tension_nominal_kv
            circuitos[i] = new Circuito(f.texto(0), f.texto(1), f.texto(2), f.texto(3), f.decimal(4));
        }
        Transformador[] transformadores = new Transformador[trafo.size()];
        for (int i = 0; i < transformadores.length; i++) {
            Csv.Fila f = trafo.get(i);
            // transformer_id,circuit_id,macromedidor_id,capacidad_kva,latitud,longitud,barrio
            transformadores[i] = new Transformador(f.texto(0), f.texto(1), f.texto(2),
                    f.decimal(3), f.decimal(4), f.decimal(5), f.texto(6));
        }
        Medidor[] medidores = new Medidor[medi.size()];
        for (int i = 0; i < medidores.length; i++) {
            Csv.Fila f = medi.get(i);
            // meter_id,transformer_id,tipo_usuario,latitud,longitud,estrato
            medidores[i] = new Medidor(f.texto(0), f.texto(1), f.texto(2), f.decimal(3), f.decimal(4), f.entero(5));
        }
        return new Topologia(circuitos, transformadores, medidores);
    }
}
