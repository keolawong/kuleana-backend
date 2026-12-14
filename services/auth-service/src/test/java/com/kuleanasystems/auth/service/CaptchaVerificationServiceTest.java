package com.kuleanasystems.auth.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class CaptchaVerificationServiceTest {

    private CaptchaVerificationService createService(boolean enabled, String secretKey, String... profiles) {
        MockEnvironment env = new MockEnvironment();
        if (profiles != null && profiles.length > 0) {
            env.setActiveProfiles(profiles);
        }
        CaptchaVerificationService service = new CaptchaVerificationService(env);
        ReflectionTestUtils.setField(service, "enabled", enabled);
        ReflectionTestUtils.setField(service, "secretKey", secretKey);
        return service;
    }

    @Test
    void mockTokensAllowedInLocalAndTestProfiles() {
        CaptchaVerificationService localService = createService(true, "", "local");
        assertThat(localService.verifyCaptcha("mock-turnstile-token", "127.0.0.1")).isTrue();
        assertThat(localService.verifyCaptcha("mock-token-local-dev", "127.0.0.1")).isTrue();

        CaptchaVerificationService testService = createService(true, "", "test");
        assertThat(testService.verifyCaptcha("mock-turnstile-token", "127.0.0.1")).isTrue();
    }

    @Test
    void mockTokensRejectedInProdAndDefaultProfiles() {
        CaptchaVerificationService prodService = createService(true, "real-secret-key", "prod");
        assertThat(prodService.verifyCaptcha("mock-turnstile-token", "203.0.113.10")).isFalse();
        assertThat(prodService.verifyCaptcha("mock-token-local-dev", "203.0.113.10")).isFalse();

        CaptchaVerificationService defaultService = createService(true, "real-secret-key");
        assertThat(defaultService.verifyCaptcha("mock-turnstile-token", "203.0.113.10")).isFalse();
    }

    @Test
    void failsClosedWhenEnabledWithBlankSecret() {
        CaptchaVerificationService service = createService(true, "", "prod");
        assertThat(service.verifyCaptcha("real-client-token", "203.0.113.10")).isFalse();

        CaptchaVerificationService whitespaceSecret = createService(true, "   ", "local");
        assertThat(whitespaceSecret.verifyCaptcha("real-client-token", "127.0.0.1")).isFalse();
    }

    @Test
    void rejectsMissingTokenWhenEnabled() {
        CaptchaVerificationService service = createService(true, "real-secret-key", "local");
        assertThat(service.verifyCaptcha("", "127.0.0.1")).isFalse();
        assertThat(service.verifyCaptcha(null, "127.0.0.1")).isFalse();
    }

    @Test
    void allowsWhenDisabled() {
        CaptchaVerificationService service = createService(false, "", "prod");
        assertThat(service.verifyCaptcha(null, "203.0.113.10")).isTrue();
    }
}
