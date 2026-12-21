package com.kuleanasystems.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InternalApiKeyValidatorTest {

    @Test
    void matchesIdenticalKeysInConstantTime() {
        assertThat(InternalApiKeyValidator.isValid("my-super-secret-internal-key", "my-super-secret-internal-key")).isTrue();
    }

    @Test
    void rejectsMismatchedNullOrBlankKeys() {
        assertThat(InternalApiKeyValidator.isValid("secret-key", "wrong-key")).isFalse();
        assertThat(InternalApiKeyValidator.isValid("secret-key", "secret-key-extra")).isFalse();
        assertThat(InternalApiKeyValidator.isValid("secret-key", null)).isFalse();
        assertThat(InternalApiKeyValidator.isValid("secret-key", "")).isFalse();
        assertThat(InternalApiKeyValidator.isValid("secret-key", "   ")).isFalse();
        assertThat(InternalApiKeyValidator.isValid(null, "secret-key")).isFalse();
        assertThat(InternalApiKeyValidator.isValid("", "secret-key")).isFalse();
        assertThat(InternalApiKeyValidator.isValid("   ", "   ")).isFalse();
    }

    @Test
    void requireConfiguredFailsWhenMissingOrBlank() {
        assertThatThrownBy(() -> InternalApiKeyValidator.requireConfigured(null, "INTERNAL_TASK_API_KEY"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INTERNAL_TASK_API_KEY");
        assertThatThrownBy(() -> InternalApiKeyValidator.requireConfigured("  ", "INTERNAL_TASK_API_KEY"))
                .isInstanceOf(IllegalStateException.class);
        InternalApiKeyValidator.requireConfigured("configured-key", "INTERNAL_TASK_API_KEY");
    }
}
