package ami.comun.analitica;

/**
 * Como se calcula la energia de un dispositivo en un mes a partir del contador acumulado.
 * [PENDIENTE: cual de los dos coincide con balance_mensual_referencia.csv se decide con la primera corrida real.]
 */
public enum MetodoEnergia {
    /** energia del mes = ultima lectura del mes - primera lectura del mes. */
    ULTIMA_MENOS_PRIMERA,
    /**
     * energia del mes = ultima lectura del mes - ultima lectura del mes anterior.
     * Si no hay mes anterior con datos (p. ej. enero) se usa la primera lectura del mes como base.
     * RIESGO CONOCIDO: en enero la base es la primera lectura, asi que se pierde el primer intervalo de 30 s
     * del anio (no hay lectura de diciembre anterior). Si el dataset real parte de un contador en cero o la
     * referencia incluye ese primer intervalo, enero no cuadrara por esa pequena diferencia.
     * [PENDIENTE: la corrida real dice si enero cuadra; no se inventa una tercera variante antes de ver los datos.]
     */
    ULTIMA_MENOS_ULTIMA_MES_ANTERIOR
}
