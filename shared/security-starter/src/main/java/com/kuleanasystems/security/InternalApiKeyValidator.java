package com.kuleanasystems.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Utility for constant-time verification of internal service-to-service API keys.
 */
public final class InternalApiKeyValidator {

    /**
     * Minimum required character length for configured internal service-to-service API keys.
     */
    public static final int MIN_KEY_LENGTH = 16;

    private InternalApiKeyValidator() {}

    /**
     * Performs a constant-time comparison of a provided internal API key against the configured expected key.
     * Returns {@code false} if either key is {@code null}, blank, or if the expected key is shorter than
     * {@link #MIN_KEY_LENGTH}.
     *
     * @param expectedKey the configured secret key
     * @param providedKey the key supplied by the incoming request
     * @return {@code true} if both keys are non-blank, meet minimum length, and match in constant time
     */
    public static boolean isValid(String expectedKey, String providedKey) {
        if (expectedKey == null || expectedKey.isBlank() || expectedKey.length() < MIN_KEY_LENGTH
                || providedKey == null || providedKey.isBlank()) {
            return false;
        }
        byte[] expectedBytes = expectedKey.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = providedKey.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }

    /**
     * Validates that a configured internal API key is non-blank and meets {@link #MIN_KEY_LENGTH} at startup (fail-fast).
     *
     * @param expectedKey  the configured secret key
     * @param propertyName the configuration property or env var name for error reporting
     * @throws IllegalStateException if the key is null, blank, or shorter than {@link #MIN_KEY_LENGTH}
     */
    public static void requireConfigured(String expectedKey, String propertyName) {
        if (expectedKey == null || expectedKey.isBlank()) {
            throw new IllegalStateException(propertyName + " must be configured and non-blank");
        }
        if (expectedKey.length() < MIN_KEY_LENGTH) {
            throw new IllegalStateException(
                    propertyName + " must be at least " + MIN_KEY_LENGTH + " characters long");
        }
    }
}
