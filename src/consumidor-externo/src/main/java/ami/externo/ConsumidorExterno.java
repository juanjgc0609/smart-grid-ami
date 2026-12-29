package ami.externo;

import SmartGrid.AccesoDenegado;
import SmartGrid.ConsultaExternaPrx;
import SmartGrid.ConsumoMensual;
import SmartGrid.Credencial;
import SmartGrid.ErrorAmi;
import SmartGrid.GestorSesionPrx;
import SmartGrid.IndiceCalidad;
import SmartGrid.Sesion;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.LocalException;
import com.zeroc.Ice.ObjectPrx;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.util.Locale;

/**
 * R14: cliente de un tercero externo (p. ej. un regulador). Solo conoce el contrato Slice y la direccion del
 * Proxy de proteccion (en el .cfg): no usa el registro ni las clases comunes del proyecto.
 *
 * Uso: ConsumidorExterno {@code <cfg> <usuario> <zona> <mesDesde> <mesHasta>}
 * La clave se lee de la variable de entorno AMI_CLAVE (nunca de la linea de comandos, donde quedaria visible).
 * Codigos de salida: 0 bien, 1 error, 2 acceso denegado.
 */
public final class ConsumidorExterno {

    private static final int SALIDA_BIEN = 0;
    private static final int SALIDA_ERROR = 1;
    private static final int SALIDA_DENEGADO = 2;

    private ConsumidorExterno() { }

    public static void main(String[] args) {
        System.exit(ejecutar(args));
    }

    /** Hace todo el trabajo y devuelve el codigo de salida (separado de main para poder probarlo). */
    static int ejecutar(String[] args) {
        if (args.length != 5) {
            System.err.println("Uso: ConsumidorExterno <cfg> <usuario> <zona> <mesDesde> <mesHasta>   (clave en AMI_CLAVE)");
            return SALIDA_ERROR;
        }
        String clave = System.getenv("AMI_CLAVE");
        if (clave == null || clave.isEmpty()) {
            System.err.println("Falta la variable de entorno AMI_CLAVE con la clave del usuario");
            return SALIDA_ERROR;
        }
        String usuario = args[1];
        String zona = args[2];
        int mesDesde;
        int mesHasta;
        try {
            mesDesde = Integer.parseInt(args[3]);
            mesHasta = Integer.parseInt(args[4]);
        } catch (NumberFormatException e) {
            System.err.println("mesDesde y mesHasta deben ser numeros enteros");
            return SALIDA_ERROR;
        }

        Properties props = Util.createProperties();
        try {
            props.load(args[0]);
        } catch (LocalException e) {
            System.err.println("ERROR: no se pudo leer el archivo de configuracion " + args[0] + ": " + e);
            return SALIDA_ERROR;
        }
        InitializationData datos = new InitializationData();
        datos.properties = props;
        try (Communicator com = Util.initialize(datos)) {
            ObjectPrx proxySesion = com.propertyToProxy("Sesion.Proxy");
            ObjectPrx proxyConsulta = com.propertyToProxy("Consulta.Proxy");
            if (proxySesion == null || proxyConsulta == null) {
                System.err.println("Faltan Sesion.Proxy o Consulta.Proxy en " + args[0]);
                return SALIDA_ERROR;
            }
            GestorSesionPrx gestor = GestorSesionPrx.checkedCast(proxySesion);
            ConsultaExternaPrx consulta = ConsultaExternaPrx.checkedCast(proxyConsulta);
            if (gestor == null || consulta == null) {
                System.err.println("ERROR: los proxies de " + args[0] + " no corresponden a GestorSesion y ConsultaExterna");
                return SALIDA_ERROR;
            }
            return consultar(gestor, consulta, usuario, clave, zona, mesDesde, mesHasta);
        } catch (LocalException e) {
            System.err.println("ERROR: no se pudo contactar el servicio: " + e);
            return SALIDA_ERROR;
        }
    }

    private static int consultar(GestorSesionPrx gestor, ConsultaExternaPrx consulta, String usuario, String clave,
                                 String zona, int mesDesde, int mesHasta) {
        String token = null;
        try {
            Sesion sesion = gestor.iniciarSesion(usuario, clave);
            token = sesion.token;
            Credencial credencial = new Credencial(token, new String[0]);   // las zonas las pone el servidor
            IndiceCalidad[] indices = consulta.consultarIndices(credencial, zona, mesDesde, mesHasta);
            ConsumoMensual[] historial = consulta.consultarHistorialConsumo(credencial, zona, mesDesde, mesHasta);
            imprimirIndices(zona, mesDesde, mesHasta, indices);
            imprimirHistorial(zona, mesDesde, mesHasta, historial);
            return SALIDA_BIEN;
        } catch (AccesoDenegado e) {
            System.out.println("DENEGADO: " + e.razon);
            return SALIDA_DENEGADO;
        } catch (ErrorAmi e) {
            System.err.println("ERROR: " + e.razon);
            return SALIDA_ERROR;
        } catch (LocalException e) {
            System.err.println("ERROR: fallo de comunicacion: " + e);
            return SALIDA_ERROR;
        } finally {
            cerrarSesion(gestor, token);
        }
    }

    private static void cerrarSesion(GestorSesionPrx gestor, String token) {
        if (token == null) {
            return;
        }
        try {
            gestor.cerrarSesion(token);
        } catch (RuntimeException e) {
            // cerrarSesion no declara excepciones en el Slice: un fallo llega como LocalException (o similar)
            // y no debe cambiar el codigo de salida original
            System.err.println("AVISO: no se pudo cerrar la sesion: " + e);
        }
    }

    private static void imprimirIndices(String zona, int desde, int hasta, IndiceCalidad[] indices) {
        System.out.println("INDICES DE CALIDAD - zona " + zona + ", meses " + desde + " a " + hasta);
        System.out.println(String.format(Locale.ROOT, "%-8s %4s %16s %16s %10s %11s %8s %12s",
                "zona", "mes", "inyectada_kWh", "medidores_kWh", "perdidas_%", "alto_riesgo", "cortes", "hundimientos"));
        for (IndiceCalidad i : indices) {
            System.out.println(String.format(Locale.ROOT, "%-8s %4d %16.2f %16.2f %10.2f %11d %8d %12d",
                    i.zona, i.mes, i.energiaInyectadaKwh, i.energiaMedidoresKwh, i.porcentajePerdidas,
                    i.transformadoresAltoRiesgo, i.eventosCorte, i.eventosHundimiento));
        }
        if (indices.length == 0) {
            System.out.println("(sin datos en el rango)");
        }
    }

    private static void imprimirHistorial(String zona, int desde, int hasta, ConsumoMensual[] historial) {
        System.out.println();
        System.out.println("HISTORIAL DE CONSUMO - zona " + zona + ", meses " + desde + " a " + hasta);
        System.out.println(String.format(Locale.ROOT, "%-14s %4s %14s %10s %10s",
                "transformador", "mes", "energia_kWh", "con_datos", "esperados"));
        for (ConsumoMensual c : historial) {
            System.out.println(String.format(Locale.ROOT, "%-14s %4d %14.2f %10d %10d",
                    c.transformerId, c.mes, c.energiaKwh, c.medidoresConDatos, c.medidoresEsperados));
        }
        if (historial.length == 0) {
            System.out.println("(sin datos en el rango)");
        }
    }
}
