package ami.cliente.vista;

import SmartGrid.EstadoOperativo;
import SmartGrid.EstadoTransformador;
import SmartGrid.ResultadoAnalitica;
import SmartGrid.Sesion;
import ami.cliente.modelo.OyenteModelo;
import ami.cliente.modelo.ResumenCircuito;
import ami.cliente.modelo.ResumenMes;
import java.util.List;
import java.util.Map;

// MVC, Vista: contrato de lo que se puede mostrar. La implementacion actual es de consola (VistaConsola);
// se puede reemplazar (p. ej. por Swing) sin tocar el modelo ni el controlador.
// Como OyenteModelo, recibe tambien los avisos del modelo (alertas en tiempo real).
public interface Vista extends OyenteModelo {
    void mostrarPrompt();

    void mostrarAyuda();

    void mostrarMensaje(String texto);

    void mostrarError(String texto);

    void mostrarSesion(Sesion sesion);

    void mostrarResumen(List<ResumenCircuito> circuitos, Map<EstadoOperativo, Integer> total);

    void mostrarTransformadores(String titulo, List<EstadoTransformador> lista);

    void mostrarAlertas(List<EstadoTransformador> alertas);

    void mostrarResultadoBalance(ResultadoAnalitica resultado, List<ResumenMes> tablaMeses);
}
