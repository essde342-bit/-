package me.essde342.authgate;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

final class PasswordHasher {
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int SALT_BYTES = 16;
    private static final int HASH_BITS = 256;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    static PasswordData create(String password, int iterations) throws GeneralSecurityException {
        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);

        byte[] hash = derive(password, salt, iterations);
        Base64.Encoder encoder = Base64.getEncoder();

        return new PasswordData(
                encoder.encodeToString(salt),
                encoder.encodeToString(hash),
                iterations
        );
    }

    static boolean verify(
            String password,
            String encodedSalt,
            String encodedExpectedHash,
            int iterations
    ) throws GeneralSecurityException {
        Base64.Decoder decoder = Base64.getDecoder();
        byte[] salt = decoder.decode(encodedSalt);
        byte[] expectedHash = decoder.decode(encodedExpectedHash);
        byte[] actualHash = derive(password, salt, iterations);

        return MessageDigest.isEqual(expectedHash, actualHash);
    }

    private static byte[] derive(String password, byte[] salt, int iterations)
            throws GeneralSecurityException {
        char[] passwordChars = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(passwordChars, salt, iterations, HASH_BITS);

        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(ALGORITHM);
            return factory.generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
            java.util.Arrays.fill(passwordChars, Character.MIN_VALUE);
        }
    }

    record PasswordData(String salt, String hash, int iterations) {
    }
}
