package com.kuleanasystems.auth.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.List;

@Slf4j
@Service
public class CaptchaVerificationService {

    @Value("${security.captcha.turnstile.secret-key:}")
    private String secretKey;

    @Value("${security.captcha.turnstile.enabled:true}")
    private boolean enabled;

    private final Environment environment;
    private final RestClient restClient;

    @Autowired
    public CaptchaVerificationService(Environment environment) {
        this(environment, RestClient.builder()
                .baseUrl("https://challenges.cloudflare.com")
                .build());
    }

    CaptchaVerificationService(Environment environment, RestClient restClient) {
        this.environment = environment;
        this.restClient = restClient;
    }

    public boolean verifyCaptcha(String token, String remoteIp) {
        if (!enabled) {
            log.debug("Turnstile captcha verification is disabled via configuration");
            return true;
        }

        if (!StringUtils.hasText(token)) {
            log.warn("Missing captcha token for verification");
            return false;
        }

        // Mock tokens are strictly gated behind local/test Spring profiles
        if (isMockToken(token)) {
            if (isLocalOrTestProfile()) {
                log.info("Mock captcha token accepted for local/test profile");
                return true;
            }
            log.warn("Rejected mock captcha token outside local/test Spring profiles");
            return false;
        }

        // Fail closed when enabled with a blank/missing secret key
        if (!StringUtils.hasText(secretKey)) {
            log.error("Turnstile captcha is enabled but secret-key is not configured; failing closed");
            return false;
        }

        try {
            MultiValueMap<String, String> formData = new LinkedMultiValueMap<>();
            formData.add("secret", secretKey);
            formData.add("response", token);
            if (StringUtils.hasText(remoteIp)) {
                formData.add("remoteip", remoteIp);
            }

            TurnstileResponse response = restClient.post()
                    .uri("/turnstile/v0/siteverify")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(formData)
                    .retrieve()
                    .body(TurnstileResponse.class);

            if (response != null && response.isSuccess()) {
                log.info("Turnstile captcha verified successfully");
                return true;
            } else {
                log.warn("Turnstile captcha verification failed: {}", response != null ? response.getErrorCodes() : "null response");
                return false;
            }
        } catch (Exception e) {
            log.error("Error communicating with Cloudflare Turnstile API: {}", e.getMessage(), e);
            // Fail-closed for security integrity
            return false;
        }
    }

    private boolean isMockToken(String token) {
        return "mock-turnstile-token".equalsIgnoreCase(token) || "mock-token-local-dev".equalsIgnoreCase(token);
    }

    private boolean isLocalOrTestProfile() {
        if (environment == null) {
            return false;
        }
        for (String profile : environment.getActiveProfiles()) {
            if ("local".equalsIgnoreCase(profile) || "test".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }

    @Data
    public static class TurnstileResponse {
        private boolean success;

        @JsonProperty("error-codes")
        private List<String> errorCodes;

        @JsonProperty("challenge_ts")
        private String challengeTs;

        private String hostname;
        private String action;
        private String cdata;
    }
}
