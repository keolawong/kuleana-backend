package com.kahua.assets.config;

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
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;

@Component
@Order(1)
public class RateLimitFilter implements Filter {

    private final Cache<String, Bucket> cache = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(15))
            .build();

    @Value("${security.rate-limit.bulk-per-minute:10}")
    private long bulkPerMinute;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        HttpServletRequest httpRequest = (HttpServletRequest) request;
        String path = httpRequest.getRequestURI();

        if (path != null && path.contains("/bulk")) {
            String ip = httpRequest.getRemoteAddr();
            Bucket bucket = cache.get(ip != null ? ip : "unknown", this::createNewBucket);

            if (bucket.tryConsume(1)) {
                chain.doFilter(request, response);
            } else {
                HttpServletResponse httpResponse = (HttpServletResponse) response;
                httpResponse.setStatus(429); // Too Many Requests
                httpResponse.getWriter().write("Too many bulk requests. Please try again later.");
            }
        } else {
            chain.doFilter(request, response);
        }
    }

    private Bucket createNewBucket(String key) {
        long limitPerMin = bulkPerMinute > 0 ? bulkPerMinute : 10L;
        Bandwidth limit = Bandwidth.classic(limitPerMin, Refill.greedy(limitPerMin, Duration.ofMinutes(1)));
        return Bucket.builder().addLimit(limit).build();
    }
}
