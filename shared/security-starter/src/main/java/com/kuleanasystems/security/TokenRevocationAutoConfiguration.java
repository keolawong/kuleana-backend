package com.kuleanasystems.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configuration providing a fallback {@link TokenRevocationChecker} bean when a service
 * does not supply its own persistent/distributed implementation (such as auth-service's DB-backed checker).
 */
@AutoConfiguration
public class TokenRevocationAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(TokenRevocationChecker.class)
    public TokenRevocationChecker fallbackTokenRevocationChecker() {
        log.warn("No custom TokenRevocationChecker bean found; falling back to no-op checker. "
                + "Configure a DB/cache-backed TokenRevocationChecker for cross-service revocation enforcement.");
        return (token, username, issuedAt) -> false;
    }
}
