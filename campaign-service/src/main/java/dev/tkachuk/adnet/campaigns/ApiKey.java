package dev.tkachuk.adnet.campaigns;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * How a caller proves who it is. A key is 256 random bits and not a password that a person has made up, so its plain
 * SHA-256 is safe to store: nobody can try them all.
 */
record ApiKey(String value) {

    private static final int RANDOM_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Spring looks for a public method of this name when it reads the settings. */
    public static ApiKey of(String value) {
        return new ApiKey(value);
    }

    static ApiKey random() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return new ApiKey(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
    }

    byte[] hash() {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }

    /** Takes the same time wherever the first difference is. */
    boolean matches(ApiKey other) {
        return MessageDigest.isEqual(hash(), other.hash());
    }

    /** A key must not end up in a log. */
    @Override
    public String toString() {
        return "***";
    }
}
