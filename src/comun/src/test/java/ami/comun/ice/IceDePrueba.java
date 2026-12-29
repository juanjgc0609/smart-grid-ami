package ami.comun.ice;

import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import java.util.function.BooleanSupplier;

/** Utilidades de las pruebas con ICE real: puertos efimeros en 127.0.0.1, nunca puertos fijos. */
public final class IceDePrueba {

    private IceDePrueba() { }

    public static Properties propiedades() {
        Properties p = Util.createProperties();
        p.setProperty("Ice.ThreadPool.Server.Size", "4");
        p.setProperty("Ice.ThreadPool.Server.SizeMax", "8");
        return p;
    }

    public static Communicator nuevo() {
        com.zeroc.Ice.InitializationData datos = new com.zeroc.Ice.InitializationData();
        datos.properties = propiedades();
        return Util.initialize(datos);
    }

    /** Adaptador activo en tcp -h 127.0.0.1 -p 0 (el puerto real queda en los proxies que crea). */
    public static ObjectAdapter adaptador(Communicator com, String nombre) {
        com.getProperties().setProperty(nombre + ".Endpoints", "tcp -h 127.0.0.1 -p 0");
        ObjectAdapter a = com.createObjectAdapter(nombre);
        a.activate();
        return a;
    }

    /** Espera acotada de una condicion (sin dormir un tiempo fijo): true si se cumplio antes del limite. */
    public static boolean esperar(BooleanSupplier condicion, long limiteMs) throws InterruptedException {
        long fin = System.currentTimeMillis() + limiteMs;
        while (System.currentTimeMillis() < fin) {
            if (condicion.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condicion.getAsBoolean();
    }
}
