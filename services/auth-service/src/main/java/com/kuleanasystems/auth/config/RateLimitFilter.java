package com.kuleanasystems.auth.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;

@Component
@Order(1)
public class RateLimitFilter implements Filter {

    private final Cache<String, Bucket> cache = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(15))
            .maximumSize(50_000)
            .build();

    @Value("${security.rate-limit.auth-per-minute:10}")
    private long authPerMinute = 10;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        HttpServletRequest httpRequest = (HttpServletRequest) request;
        String path = httpRequest.getRequestURI();

        if (isRateLimitedAuthEndpoint(path)) {
            // Rely on server.forward-headers-strategy=framework and fall back to first X-Forwarded-For hop
            String clientIp = resolveClientIp(httpRequest);
            String key = clientIp != null ? clientIp : "unknown";
            Bucket bucket = cache.get(key, this::createNewBucket);

            if (bucket != null && bucket.tryConsume(1)) {
                chain.doFilter(request, response);
            } else {
                HttpServletResponse httpResponse = (HttpServletResponse) response;
                httpResponse.setStatus(429);
                httpResponse.setContentType(MediaType.APPLICATION_JSON_VALUE);
                httpResponse.getWriter().write("{\"error\":\"Too Many Requests\",\"message\":\"Too many requests. Please try again later.\"}");
            }
        } else {
            chain.doFilter(request, response);
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        return request.getRemoteAddr();
    }

    private boolean isRateLimitedAuthEndpoint(String path) {
        if (path == null) {
            return false;
        }
        return path.equals("/api/auth/login")
                || path.equals("/api/auth/refresh")
                || path.equals("/api/auth/switch-org")
                || path.equals("/api/auth/register")
                || path.equals("/api/auth/reset-password")
                || path.equals("/api/auth/link-account")
                || path.startsWith("/api/auth/security-questions/challenge/");
    }

    private Bucket createNewBucket(String key) {
        long limitPerMinute = Math.max(1L, authPerMinute);
        Bandwidth limit = Bandwidth.classic(limitPerMinute, Refill.greedy(limitPerMinute, Duration.ofMinutes(1)));
        return Bucket.builder().addLimit(limit).build();
    }
}
