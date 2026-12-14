package com.kuleanasystems.auth.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Configuration
@EnableCaching
public class CacheConfig {

    public static final String USER_AUTH_CACHE = "userAuthEvictions";
    public static final String TOKEN_CACHE = "revokedTokens";
    public static final String TOKEN_REVOCATION_LOOKUP_CACHE = "revokedTokenLookup";
    public static final String APPLICATION_CACHE = "applications";

    @Bean
    public CacheManager cacheManager() {
        SimpleCacheManager cacheManager = new SimpleCacheManager();
        cacheManager.setCaches(List.of(
                new CaffeineCache(TOKEN_CACHE, Caffeine.newBuilder()
                        .expireAfterWrite(24, TimeUnit.HOURS)
                        .maximumSize(10_000)
                        .build()),
                new CaffeineCache(TOKEN_REVOCATION_LOOKUP_CACHE, Caffeine.newBuilder()
                        .expireAfterWrite(30, TimeUnit.SECONDS)
                        .maximumSize(50_000)
                        .build()),
                new CaffeineCache(USER_AUTH_CACHE, Caffeine.newBuilder()
                        .expireAfterWrite(24, TimeUnit.HOURS)
                        .maximumSize(10_000)
                        .build()),
                new CaffeineCache(APPLICATION_CACHE, Caffeine.newBuilder()
                        .expireAfterWrite(1, TimeUnit.HOURS)
                        .maximumSize(1_000)
                        .build())
        ));
        cacheManager.afterPropertiesSet();
        return cacheManager;
    }
}
