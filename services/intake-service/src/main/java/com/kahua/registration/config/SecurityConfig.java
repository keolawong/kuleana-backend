package com.kahua.registration.config;

import com.kuleanasystems.security.InternalServiceAuthFilter;
import com.kuleanasystems.security.context.TenantContextFilter;
import com.kuleanasystems.security.jwt.JwtAuthenticationFilter;
import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfigurationSource;

/**
 * Intake-service SecurityFilterChain aligned with {@code shared:security-starter}:
 * RS256 JWKS verification via {@link JwtAuthenticationFilter}, strict {@code X-Org-Id}
 * enforcement via {@link TenantContextFilter}, actuator locked to
 * {@code ROLE_KULE_SUPER_ADMIN}, and {@code /api/internal/**} locked to {@code ROLE_SERVICE}.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Value("${springdoc.swagger-ui.enabled:false}")
    private boolean swaggerEnabled;

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            CorsConfigurationSource corsConfigurationSource,
            InternalServiceAuthFilter internalServiceAuthFilter,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            TenantContextFilter tenantContextFilter
    ) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .csrf(AbstractHttpConfigurer::disable)
                .headers(headers -> headers
                        .frameOptions(frameOptions -> frameOptions.deny())
                )
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                            .requestMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness", "/error").permitAll()
                            .requestMatchers("/actuator/**").hasRole(PlatformRole.KULE_SUPER_ADMIN.name())
                            .requestMatchers("/api/internal/**").hasRole(PlatformRole.SERVICE.name())
                            .requestMatchers(HttpMethod.GET, "/api/registration/forms/*").permitAll()
                            .requestMatchers(HttpMethod.POST, "/api/registration/forms/*/quote").permitAll()
                            .requestMatchers(HttpMethod.POST, "/api/registration/tracking/events").permitAll();

                    if (swaggerEnabled) {
                        auth.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
                    } else {
                        auth.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").denyAll();
                    }

                    auth.anyRequest().authenticated();
                });

        http.addFilterBefore(internalServiceAuthFilter, UsernamePasswordAuthenticationFilter.class);
        http.addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        http.addFilterAfter(tenantContextFilter, JwtAuthenticationFilter.class);

        return http.build();
    }
}
