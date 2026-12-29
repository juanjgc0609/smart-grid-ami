package ami.dist.repositorio;

import SmartGrid.AccesoDenegado;
import SmartGrid.ConsultaExterna;
import SmartGrid.ConsumoMensual;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.IndiceCalidad;
import ami.comun.consulta.CalculadorIndices;
import com.zeroc.Ice.Current;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Proxy de proteccion (R14): este es el RealSubject. Solo es alcanzable por ProxyAccesoConsultaExterna, que ya
 * validó la sesión. Aun asi vuelve a comprobar que la zona pedida esta entre las de la credencial
 * (defensa en profundidad) y solo devuelve filas de esa zona. Anunciado en el registro como ConsultaExterna.Interno.
 *
 * Limitacion de seguridad: este RealSubject confia en las zonas de la credencial que le pasa el Proxy. La proteccion
 * depende de que el puerto del repositorio solo sea accesible desde la maquina de acceso (misma limitacion que
 * estado-red, regla C5; no se configuro IceSSL).
 *
 * Errores: los de validacion propia (ErrorConsulta) pasan tal cual; los demas (base de datos, bugs) se vuelven
 * "consulta externa no disponible" y el detalle queda en System.err (ver CalculadorIndices.paraTercero).
 *
 * Decision de diseno: el rol Operador puede usar la consulta externa en su zona (regulador01 comparte ese rol).
 */
public final class ConsultaExternaI implements ConsultaExterna {

    private final CalculadorIndices calculador;
    private final AtomicLong consultas = new AtomicLong();

    public ConsultaExternaI(CalculadorIndices calculador) {
        this.calculador = calculador;
    }

    @Override
    public IndiceCalidad[] consultarIndices(Credencial c, String zona, int mesDesde, int mesHasta, Current actual)
            throws AccesoDenegado, ErrorAmi {
        exigirZona(c, zona);
        consultas.incrementAndGet();
        try {
            return calculador.indices(zona, mesDesde, mesHasta);
        } catch (ErrorAmi | RuntimeException e) {
            throw CalculadorIndices.paraTercero(e);        // oculta el detalle interno (tablas, SQL)
        }
    }

    @Override
    public ConsumoMensual[] consultarHistorialConsumo(Credencial c, String zona, int mesDesde, int mesHasta,
                                                      Current actual) throws AccesoDenegado, ErrorAmi {
        exigirZona(c, zona);
        consultas.incrementAndGet();
        try {
            return calculador.historial(zona, mesDesde, mesHasta);
        } catch (ErrorAmi | RuntimeException e) {
            throw CalculadorIndices.paraTercero(e);        // oculta el detalle interno (tablas, SQL)
        }
    }

    private static void exigirZona(Credencial c, String zona) throws AccesoDenegado {
        boolean permitida = c != null && c.zonas != null && zona != null && Arrays.asList(c.zonas).contains(zona);
        if (!permitida) {
            throw new AccesoDenegado("zona no permitida para la sesion: " + zona);
        }
    }

    public long consultas() {
        return consultas.get();
    }
}
