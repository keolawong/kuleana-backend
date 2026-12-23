package com.kuleanasystems.security;

import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Authenticates internal service-to-service requests targeting {@code /api/internal/**}
 * using a constant-time verified API key header ({@code X-Internal-Service-Key}) and grants
 * {@code ROLE_SERVICE}.
 *
 * <p>Never permits unauthenticated access to {@code /api/internal/**}.</p>
 */
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InternalServiceAuthFilter.class);

    public static final String INTERNAL_PATH_PREFIX = "/api/internal/";
    public static final String HEADER_INTERNAL_KEY = "X-Internal-Service-Key";

    private final String expectedServiceKey;

    public InternalServiceAuthFilter(String expectedServiceKey) {
        this.expectedServiceKey = expectedServiceKey;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith(INTERNAL_PATH_PREFIX);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String providedKey = request.getHeader(HEADER_INTERNAL_KEY);

        if (InternalApiKeyValidator.isValid(expectedServiceKey, providedKey)) {
            UsernamePasswordAuthenticationToken serviceAuth = new UsernamePasswordAuthenticationToken(
                    "internal-service",
                    null,
                    List.of(new SimpleGrantedAuthority(PlatformRole.SERVICE.asAuthority()))
            );
            SecurityContextHolder.getContext().setAuthentication(serviceAuth);
        } else {
            log.warn("SECURITY event=internal_service_auth_failed path={} method={}",
                    request.getRequestURI(), request.getMethod());
        }

        filterChain.doFilter(request, response);
    }
}
