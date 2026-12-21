package com.kahua.tracker.security;

import com.kuleanasystems.security.InternalApiKeyValidator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Authenticates internal Cloud Tasks / Scheduler webhooks under {@code /api/internal/tasks/**}
 * using constant-time verification of {@code X-Internal-Task-Key}.
 * Closes the legacy {@code permitAll()} gap in {@code SecurityConfig}.
 */
@Component
@Slf4j
public class InternalTaskApiKeyFilter extends OncePerRequestFilter {

    public static final String INTERNAL_TASK_AUTHORITY = "ROLE_INTERNAL_TASK";
    public static final String HEADER_NAME = "X-Internal-Task-Key";

    private final String internalApiKey;

    public InternalTaskApiKeyFilter(@Value("${security.internal-task-api-key:}") String internalApiKey) {
        this.internalApiKey = internalApiKey;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path == null || !path.startsWith("/api/internal/tasks/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String providedKey = request.getHeader(HEADER_NAME);
        if (!InternalApiKeyValidator.isValid(internalApiKey, providedKey)) {
            log.warn("Rejected unauthorized internal task call: {} {}", request.getMethod(), request.getRequestURI());
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Unauthorized internal task request\"}");
            return;
        }

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "internal-task-service",
                null,
                List.of(new SimpleGrantedAuthority(INTERNAL_TASK_AUTHORITY))
        );
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        filterChain.doFilter(request, response);
    }
}
