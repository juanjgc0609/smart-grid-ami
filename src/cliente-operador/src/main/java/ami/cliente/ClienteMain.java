package ami.cliente;

import ami.cliente.control.ControladorOperador;
import ami.cliente.modelo.ModeloRed;
import ami.cliente.red.ConexionServicios;
import ami.cliente.red.ConfiguracionCliente;
import ami.cliente.red.RegistroLatencias;
import ami.cliente.vista.VistaConsola;
import com.zeroc.Ice.Communicator;
import com.zeroc.Ice.InitializationData;
import com.zeroc.Ice.ObjectAdapter;
import com.zeroc.Ice.Util;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

// Arma el MVC y lee comandos de la entrada estandar.
// Uso: ClienteMain [ruta.cfg] [--Propiedad=valor ...]
public class ClienteMain {

    public static void main(String[] args) throws IOException {
        InitializationData datos = new InitializationData();
        datos.properties = ConfiguracionCliente.cargar(args, "config/cliente-monolito.cfg");
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);

        try (Communicator com = Util.initialize(datos)) {
            // Adaptador de callbacks: el servicio de estado nos llama por aqui (Callback.Endpoints en el .cfg)
            ObjectAdapter adaptador = com.createObjectAdapter("Callback");
            adaptador.activate();

            // Modelo -> Vista (oyente); Controlador con modelo, vista y servicios
            ModeloRed modelo = new ModeloRed(50);
            VistaConsola vista = new VistaConsola(out);
            modelo.agregarOyente(vista);
            RegistroLatencias latencias = new RegistroLatencias(100_000);
            ConexionServicios servicios = new ConexionServicios(com, adaptador, modelo, latencias);
            ControladorOperador controlador = new ControladorOperador(modelo, vista, servicios);
            // Cliente.VigilanciaSeg: cada cuantos segundos se revisa la suscripcion (0 = no vigilar)
            controlador.iniciarVigilancia(com.getProperties().getPropertyAsIntWithDefault("Cliente.VigilanciaSeg", 5));

            vista.mostrarMensaje("Consola del operador - Smart Grid AMI");
            vista.mostrarAyuda();
            BufferedReader entrada = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            boolean seguir = true;
            while (seguir) {
                vista.mostrarPrompt();
                String linea = entrada.readLine();
                if (linea == null) {          // fin de la entrada: cerrar como si escribiera "salir"
                    controlador.procesar("salir");
                    seguir = false;
                } else {
                    seguir = controlador.procesar(linea);
                }
            }
        }
    }
}
