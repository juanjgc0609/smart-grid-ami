package ami.monolito;

import SmartGrid.AccesoDenegado;
import SmartGrid.ConsultaExterna;
import SmartGrid.ConsumoMensual;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.IndiceCalidad;
import SmartGrid.Rol;
import SmartGrid.Sesion;
import ami.comun.consulta.CalculadorIndices;
import ami.comun.seguridad.ControlAcceso;
import com.zeroc.Ice.Current;
import java.util.Arrays;

/**
 * R14 en el monolito: el mismo contrato ConsultaExterna, atendido de forma sincrona en el mismo proceso.
 * Aqui no hay Proxy ni RealSubject separados: este servant valida la sesion, comprueba que la zona sea
 * una de las de la sesion y calcula. Ante un fallo interno responde lo mismo que la distribuida
 * ("consulta externa no disponible"). El rol Operador puede usar la consulta en su zona (regulador01 lo comparte). El cliente externo es el mismo que para la distribuida.
 */
public class ConsultaExternaMonolito implements ConsultaExterna {

    private final ControlAcceso control;
    private final CalculadorIndices calculador;

    public ConsultaExternaMonolito(ControlAcceso control, CalculadorIndices calculador) {
        this.control = control;
        this.calculador = calculador;
    }

    @Override
    public IndiceCalidad[] consultarIndices(Credencial c, String zona, int mesDesde, int mesHasta, Current current)
            throws AccesoDenegado, ErrorAmi {
        exigirZonaPropia(c, zona);
        try {
            return calculador.indices(zona, mesDesde, mesHasta);
        } catch (ErrorAmi | RuntimeException e) {
            throw CalculadorIndices.paraTercero(e);        // igual que ConsultaExternaI
        }
    }

    @Override
    public ConsumoMensual[] consultarHistorialConsumo(Credencial c, String zona, int mesDesde, int mesHasta,
                                                      Current current) throws AccesoDenegado, ErrorAmi {
        exigirZonaPropia(c, zona);
        try {
            return calculador.historial(zona, mesDesde, mesHasta);
        } catch (ErrorAmi | RuntimeException e) {
            throw CalculadorIndices.paraTercero(e);        // igual que ConsultaExternaI
        }
    }

    /** Sesion valida y zona entre las de la sesion (las zonas de la credencial del cliente se ignoran). */
    private void exigirZonaPropia(Credencial c, String zona) throws AccesoDenegado {
        Sesion s = control.exigir(c, Rol.Operador);
        if (zona == null || !Arrays.asList(s.zonas).contains(zona)) {
            throw new AccesoDenegado("zona no permitida para la sesion: " + zona);
        }
    }
}
