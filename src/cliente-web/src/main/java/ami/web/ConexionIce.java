package ami.web;

import ami.cliente.red.ConfiguracionCliente;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Properties;
import com.zeroc.Ice.Util;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// Un solo communicator ICE para todo el servidor web y un solo adaptador de callbacks ("Callback"), igual que el
// cliente de consola. Cada sesion web registra en el su propio ObservadorEstado (ConexionServicios.suscribir).
//   ami.web.cfg             .cfg del cliente: Cliente.Modo=registro (distribuida) o directo (monolito)
//   ami.web.registro-proxy  si no esta vacio, reemplaza Registro.Proxy (registro en otra maquina)
//   ami.web.callback        si no esta vacio, reemplaza Callback.Endpoints (p. ej. "tcp -h 192.168.113.65"):
//                           los servicios deben poder abrir conexion a esta direccion para los callbacks
@Component
public class ConexionIce {

    private final Communicator communicator;
    private final ObjectAdapter adaptadorCallback;
    private final String modo;

    public ConexionIce(@Value("${ami.web.cfg:config/cliente-web.cfg}") String cfg,
                       @Value("${ami.web.registro-proxy:}") String registroProxy,
                       @Value("${ami.web.callback:}") String callback) {
        InitializationData datos = new InitializationData();
        Properties props = ConfiguracionCliente.cargar(new String[] {cfg}, cfg);
        if (!registroProxy.isBlank()) {
            props.setProperty("Registro.Proxy", registroProxy.trim());
        }
        if (!callback.isBlank()) {
            props.setProperty("Callback.Endpoints", callback.trim());
        }
        datos.properties = props;
        communicator = Util.initialize(datos);
        try {
            adaptadorCallback = communicator.createObjectAdapter("Callback");
            adaptadorCallback.activate();
        } catch (RuntimeException e) {
            communicator.destroy();
            throw e;
        }
        modo = props.getPropertyWithDefault("Cliente.Modo", "directo");
    }

    public Communicator communicator() {
        return communicator;
    }

    public ObjectAdapter adaptadorCallback() {
        return adaptadorCallback;
    }

    // "registro" (distribuida, Broker) o "directo" (monolito)
    public String modo() {
        return modo;
    }

    public int vigilanciaSeg() {
        return communicator.getProperties().getPropertyAsIntWithDefault("Cliente.VigilanciaSeg", 5);
    }

    @PreDestroy
    public void cerrar() {
        communicator.destroy();
    }
}
