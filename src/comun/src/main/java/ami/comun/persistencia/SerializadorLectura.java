package ami.comun.persistencia;

import SmartGrid.Lectura;

/**
 * Pasa una Lectura a texto simple (y de vuelta) para guardarla en la bandeja de entrada del Reliable Messaging.
 * Formato: meterId|transformerId|tsMedicion|voltaje|potencia|energia|codigo|tsEmision.
 * Los identificadores no pueden contener '|' ni ser nulos; motivoInvalido lo comprueba ANTES de abrir una
 * transaccion, para que una senal mala no bloquee el lote de las buenas.
 */
public final class SerializadorLectura {
    private SerializadorLectura() { }

    /** Por que la lectura no se puede serializar, o null si esta bien. */
    public static String motivoInvalido(Lectura l) {
        if (l == null) {
            return "lectura nula";
        }
        if (l.meterId == null || l.transformerId == null || l.codigoEvento == null) {
            return "meterId, transformerId o codigoEvento nulo";
        }
        if (l.meterId.indexOf('|') >= 0 || l.transformerId.indexOf('|') >= 0 || l.codigoEvento.indexOf('|') >= 0) {
            return "un identificador contiene el separador '|'";
        }
        return null;
    }

    /** Lanza IllegalArgumentException si la lectura no es serializable (ver motivoInvalido). */
    public static String serializar(Lectura l) {
        String motivo = motivoInvalido(l);
        if (motivo != null) {
            throw new IllegalArgumentException("Lectura no serializable: " + motivo);
        }
        return l.meterId + "|" + l.transformerId + "|" + l.tsMedicion + "|" + l.voltajeRms + "|"
                + l.potenciaActivaKw + "|" + l.energiaAcumuladaKwh + "|" + l.codigoEvento + "|" + l.tsEmision;
    }

    /** Inversa de serializar. Lanza IllegalArgumentException si el texto no tiene los 8 campos o un numero falla. */
    public static Lectura deserializar(String texto) {
        String[] c = texto.split("\\|", -1);
        if (c.length != 8) {
            throw new IllegalArgumentException("Payload con " + c.length + " campos, se esperaban 8: " + texto);
        }
        try {
            return new Lectura(c[0], c[1], Long.parseLong(c[2]), Double.parseDouble(c[3]),
                    Double.parseDouble(c[4]), Double.parseDouble(c[5]), c[6], Long.parseLong(c[7]));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Payload con numero invalido: " + texto, e);
        }
    }
}
