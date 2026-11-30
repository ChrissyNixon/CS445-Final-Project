
package edu.redhawk;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

public final class PasswordUtil {

    private static final int ITERATIONS = 210_000;
    private static final int LEGACY_ITERATIONS = 120_000;

    private static final int KEY_LENGTH = 256;
    private static final int SALT_LENGTH = 16;

    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordUtil() {
    }

    // Create a secure password hash.
    public static String hash(String password) throws Exception {

        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException(
                    "Password must contain at least 8 characters."
            );
        }

        byte[] salt = new byte[SALT_LENGTH];
        RANDOM.nextBytes(salt);

        byte[] hash = derive(password, salt, ITERATIONS);

        return ITERATIONS + ":"
                + Base64.getEncoder().encodeToString(salt) + ":"
                + Base64.getEncoder().encodeToString(hash);
    }

    // Verify a password against its stored hash.
    public static boolean verify(
            String password,
            String storedHash) throws Exception {

        if (password == null || storedHash == null) {
            return false;
        }

        try {

            String[] parts = storedHash.split(":");

            int iterations;
            byte[] salt;
            byte[] expected;

            // New format: iterations:salt:hash
            if (parts.length == 3) {

                iterations = Integer.parseInt(parts[0]);

                if (iterations < 100_000 || iterations > 1_000_000) {
                    return false;
                }

                salt = Base64.getDecoder().decode(parts[1]);
                expected = Base64.getDecoder().decode(parts[2]);

            // Legacy format: salt:hash
            } else if (parts.length == 2) {

                iterations = LEGACY_ITERATIONS;

                salt = Base64.getDecoder().decode(parts[0]);
                expected = Base64.getDecoder().decode(parts[1]);

            } else {
                return false;
            }

            if (salt.length < 16 || expected.length != KEY_LENGTH / 8) {
                return false;
            }

            byte[] actual = derive(password, salt, iterations);

            return MessageDigest.isEqual(expected, actual);

        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // Generate the PBKDF2 password hash.
    private static byte[] derive(
            String password,
            byte[] salt,
            int iterations) throws Exception {

        PBEKeySpec spec = new PBEKeySpec(
                password.toCharArray(),
                salt,
                iterations,
                KEY_LENGTH
        );

        try {

            return SecretKeyFactory
                    .getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();

        } finally {
            spec.clearPassword();
        }
    }
}
