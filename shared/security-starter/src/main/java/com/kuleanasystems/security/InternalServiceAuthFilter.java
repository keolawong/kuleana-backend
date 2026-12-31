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
 * using a constant-time verified API key header ({@code X-Internal-Service-Key}, with
 * backwards-compatible support for {@code X-Internal-Task-Key} and {@code X-Internal-Api-Key})
 * and grants {@code ROLE_SERVICE}.
 *
 * <p>Never permits unauthenticated access to {@code /api/internal/**}.</p>
 */
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InternalServiceAuthFilter.class);

    public static final String INTERNAL_PATH_PREFIX = "/api/internal/";
    public static final String HEADER_INTERNAL_KEY = "X-Internal-Service-Key";
    public static final String HEADER_INTERNAL_TASK_KEY = "X-Internal-Task-Key";
    public static final String HEADER_INTERNAL_API_KEY = "X-Internal-Api-Key";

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
        String providedKey = resolveProvidedKey(request);

        if (InternalApiKeyValidator.isValid(expectedServiceKey, providedKey)) {
            UsernamePasswordAuthenticationToken serviceAuth = new UsernamePasswordAuthenticationToken(
                    "internal-service",
                    null,
                    List.of(new SimpleGrantedAuthority(PlatformRole.SERVICE.asAuthority()))
            );
            SecurityContextHolder.getContext().setAuthentication(serviceAuth);
            filterChain.doFilter(request, response);
        } else {
            log.warn("SECURITY event=internal_service_auth_failed path={} method={}",
                    request.getRequestURI(), request.getMethod());
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or missing internal service key");
        }
    }

    private String resolveProvidedKey(HttpServletRequest request) {
        String primary = request.getHeader(HEADER_INTERNAL_KEY);
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        String taskKey = request.getHeader(HEADER_INTERNAL_TASK_KEY);
        if (taskKey != null && !taskKey.isBlank()) {
            return taskKey;
        }
        return request.getHeader(HEADER_INTERNAL_API_KEY);
    }
}
