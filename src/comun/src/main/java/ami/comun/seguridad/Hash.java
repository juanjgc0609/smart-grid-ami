package ami.comun.seguridad;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 en hexadecimal minuscula: igual que encode(sha256(clave), 'hex') de sql/02_semilla.sql. */
public final class Hash {
    private Hash() { }

    public static String sha256Hex(String texto) {
        try {
            byte[] resumen = MessageDigest.getInstance("SHA-256").digest(texto.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(resumen.length * 2);
            for (byte b : resumen) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible en esta JVM", e);   // no ocurre en Java 17
        }
    }
}
