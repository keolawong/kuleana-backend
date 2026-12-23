package com.kuleanasystems.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configuration providing a no-op {@link TokenRevocationChecker} bean ONLY when explicitly
 * enabled via {@code security.revocation.allow-noop=true} and no custom bean is defined.
 */
@AutoConfiguration
public class TokenRevocationAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(TokenRevocationChecker.class)
    @ConditionalOnProperty(name = "security.revocation.allow-noop", havingValue = "true")
    public TokenRevocationChecker noopTokenRevocationChecker() {
        log.warn("security.revocation.allow-noop=true is enabled: using NO-OP TokenRevocationChecker. "
                + "Do NOT enable this in production; provide a DB/cache-backed TokenRevocationChecker bean.");
        return (userId, jti, issuedAt) -> false;
    }
}
