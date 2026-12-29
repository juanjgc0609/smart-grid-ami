package ami.comun.consulta;

import SmartGrid.ErrorAmi;

/**
 * R14: error de validacion propio de la consulta externa (rango invalido, sin corrida publicada, topologia no
 * cargada). Es un ErrorAmi, pero este tipo marca que su mensaje es seguro para el tercero. Cualquier otro
 * ErrorAmi (p. ej. el texto de PostgreSQL de RepositorioJdbc) se oculta con CalculadorIndices.paraTercero.
 */
public final class ErrorConsulta extends ErrorAmi {

    private static final long serialVersionUID = 1L;

    public ErrorConsulta(String razon) {
        super(razon);
    }
}
