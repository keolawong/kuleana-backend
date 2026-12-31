package com.kuleanasystems.security;

import com.kuleanasystems.security.authz.AccessAuthorizationInterceptor;
import com.kuleanasystems.security.authz.AccessEvaluator;
import com.kuleanasystems.security.authz.SegregationOfDutiesPolicy;
import com.kuleanasystems.security.context.TenantContextFilter;
import com.kuleanasystems.security.jwt.JwksJwtVerifier;
import com.kuleanasystems.security.jwt.JwtAuthenticationFilter;
import com.kuleanasystems.security.jwt.JwtTokenProvider;
import com.kuleanasystems.security.jwt.RsaKeyProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.net.URI;
import java.time.Duration;

/**
 * Spring Boot auto-configuration wiring RS256 JWT/JWKS verification, tenant context enforcement,
 * internal service-key authentication, and annotation-based authorization interceptors.
 */
@AutoConfiguration(after = TokenRevocationAutoConfiguration.class)
@Import({BaseSecurityConfig.class, PasswordEncoderConfig.class})
public class SecurityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(RsaKeyProvider.class)
    public RsaKeyProvider rsaKeyProvider(
            Environment environment,
            @Value("${security.jwt.private-key-pem:}") String privateKeyPem,
            @Value("${security.jwt.public-key-pem:}") String publicKeyPem,
            @Value("${security.jwt.key-id:}") String keyId
    ) {
        boolean allowEphemeral = environment.acceptsProfiles(Profiles.of("local", "dev", "test"));
        return new RsaKeyProvider(privateKeyPem, publicKeyPem, keyId, allowEphemeral);
    }

    @Bean
    @ConditionalOnMissingBean(JwtTokenProvider.class)
    public JwtTokenProvider jwtTokenProvider(
            RsaKeyProvider rsaKeyProvider,
            @Value("${security.jwt.access-token-ttl-minutes:15}") long accessTokenTtlMinutes
    ) {
        return new JwtTokenProvider(rsaKeyProvider, Duration.ofMinutes(accessTokenTtlMinutes));
    }

    @Bean
    @ConditionalOnMissingBean(JwksJwtVerifier.class)
    public JwksJwtVerifier jwksJwtVerifier(
            RsaKeyProvider rsaKeyProvider,
            @Value("${security.jwt.jwks-uri:}") String jwksUri,
            @Value("${security.jwt.jwks-cache-minutes:15}") long cacheMinutes
    ) {
        if (jwksUri != null && !jwksUri.isBlank()) {
            return new JwksJwtVerifier(URI.create(jwksUri.trim()), Duration.ofMinutes(cacheMinutes));
        }
        return new JwksJwtVerifier(rsaKeyProvider.getKeyId(), rsaKeyProvider.getPublicKey());
    }

    @Bean
    @ConditionalOnMissingBean(InternalServiceAuthFilter.class)
    public InternalServiceAuthFilter internalServiceAuthFilter(
            @Value("${security.internal.service-key:}") String internalServiceKey,
            @Value("${security.internal-task-api-key:}") String legacyInternalTaskApiKey
    ) {
        String effectiveKey = (internalServiceKey != null && !internalServiceKey.isBlank())
                ? internalServiceKey
                : legacyInternalTaskApiKey;
        return new InternalServiceAuthFilter(effectiveKey);
    }

    @Bean
    @ConditionalOnMissingBean(JwtAuthenticationFilter.class)
    public JwtAuthenticationFilter jwtAuthenticationFilter(
            JwksJwtVerifier jwksJwtVerifier,
            ObjectProvider<TokenRevocationChecker> revocationCheckerProvider
    ) {
        return new JwtAuthenticationFilter(jwksJwtVerifier, revocationCheckerProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(TenantContextFilter.class)
    public TenantContextFilter tenantContextFilter() {
        return new TenantContextFilter();
    }

    @Bean
    @ConditionalOnMissingBean(SegregationOfDutiesPolicy.class)
    public SegregationOfDutiesPolicy segregationOfDutiesPolicy() {
        return new SegregationOfDutiesPolicy();
    }

    @Bean("access")
    @ConditionalOnMissingBean(AccessEvaluator.class)
    public AccessEvaluator accessEvaluator(SegregationOfDutiesPolicy sodPolicy) {
        return new AccessEvaluator(sodPolicy);
    }

    @Bean
    @ConditionalOnMissingBean(AccessAuthorizationInterceptor.class)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public AccessAuthorizationInterceptor accessAuthorizationInterceptor(AccessEvaluator accessEvaluator) {
        return new AccessAuthorizationInterceptor(accessEvaluator);
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public WebMvcConfigurer accessAuthorizationWebMvcConfigurer(
            AccessAuthorizationInterceptor interceptor
    ) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor);
            }
        };
    }
}
