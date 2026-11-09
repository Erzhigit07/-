package kz.servicecenter.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/** JDK implementation, PBKDF2-HMAC-SHA256 with an independent 128-bit salt per password. */
public final class PasswordHasher {
    private static final int ITERATIONS = 600_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    public static void validateNewPassword(char[] password) {
        if (password == null || password.length < 15 || password.length > 128) {
            throw new IllegalArgumentException("Пароль должен содержать от 15 до 128 символов. Можно использовать фразу.");
        }
        if (new String(password).isBlank()) throw new IllegalArgumentException("Пароль не может состоять только из пробелов.");
    }

    public String hash(char[] password) {
        validateNewPassword(password);
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] derived = derive(password, salt, ITERATIONS);
        try {
            return "pbkdf2-sha256$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt)
                    + "$" + Base64.getEncoder().encodeToString(derived);
        } finally { Arrays.fill(derived, (byte) 0); }
    }

    public boolean verify(char[] password, String encoded) {
        if (password == null || password.length > 128 || encoded == null) return false;
        try {
            String[] fields = encoded.split("\\$", -1);
            if (fields.length != 4 || !fields[0].equals("pbkdf2-sha256")) return false;
            int iterations = Integer.parseInt(fields[1]);
            if (iterations < ITERATIONS || iterations > 2_000_000) return false;
            byte[] salt = Base64.getDecoder().decode(fields[2]);
            byte[] expected = Base64.getDecoder().decode(fields[3]);
            if (salt.length != 16 || expected.length != 32) return false;
            byte[] actual = derive(password, salt, iterations);
            try { return MessageDigest.isEqual(expected, actual); }
            finally { Arrays.fill(actual, (byte) 0); Arrays.fill(expected, (byte) 0); }
        } catch (IllegalArgumentException error) { return false; }
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) {
        var spec = new PBEKeySpec(password, salt, iterations, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (GeneralSecurityException error) { throw new IllegalStateException("Не удалось обработать пароль.", error); }
        finally { spec.clearPassword(); }
    }
}
