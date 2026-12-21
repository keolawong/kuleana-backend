package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.config.CacheConfig;
import com.kuleanasystems.auth.entity.RevokedToken;
import com.kuleanasystems.auth.repository.RevokedTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TokenRevocationServiceTest {

    private CacheManager cacheManager;
    private TokenBlacklistService tokenBlacklistService;
    private UserAuthCacheService userAuthCacheService;
    private RevokedTokenRepository revokedTokenRepository;
    private TokenRevocationService service;

    @BeforeEach
    void setUp() {
        cacheManager = new CacheConfig().cacheManager();
        tokenBlacklistService = new TokenBlacklistService();
        ReflectionTestUtils.setField(tokenBlacklistService, "cacheManager", cacheManager);

        userAuthCacheService = new UserAuthCacheService();
        ReflectionTestUtils.setField(userAuthCacheService, "cacheManager", cacheManager);

        revokedTokenRepository = mock(RevokedTokenRepository.class);
        service = new TokenRevocationService(
                tokenBlacklistService,
                userAuthCacheService,
                revokedTokenRepository,
                cacheManager
        );
    }

    @Test
    void checksDatabaseOnCacheMissAndCachesResult() {
        String token = "jwt-revoked-on-other-instance";
        when(revokedTokenRepository.existsByToken(token)).thenReturn(true);

        assertThat(service.isRevoked(token, "alice", new Date())).isTrue();
        // Second call should hit cache and not re-query DB
        assertThat(service.isRevoked(token, "alice", new Date())).isTrue();

        verify(revokedTokenRepository, times(1)).existsByToken(token);
    }

    @Test
    void cachesNegativeDatabaseLookupBriefly() {
        String token = "jwt-active-token";
        when(revokedTokenRepository.existsByToken(token)).thenReturn(false);

        assertThat(service.isRevoked(token, "alice", new Date())).isFalse();
        assertThat(service.isRevoked(token, "alice", new Date())).isFalse();

        verify(revokedTokenRepository, times(1)).existsByToken(token);
    }

    @Test
    void revokeTokenPersistsAndImmediatelyMarksRevoked() {
        String token = "jwt-to-revoke";
        when(revokedTokenRepository.existsByToken(token)).thenReturn(false);

        service.revokeToken(token, OffsetDateTime.now().plusHours(1));

        verify(revokedTokenRepository).save(any(RevokedToken.class));
        assertThat(service.isRevoked(token, "alice", new Date())).isTrue();
    }

    @Test
    void detectsStaleTokenAfterUserEvictionWithoutDbHit() {
        Date issuedBeforeEviction = new Date(System.currentTimeMillis() - 10_000);
        userAuthCacheService.evictUser("alice");

        assertThat(service.isRevoked("some-token", "alice", issuedBeforeEviction)).isTrue();
        verify(revokedTokenRepository, never()).existsByToken(any());
    }
}
