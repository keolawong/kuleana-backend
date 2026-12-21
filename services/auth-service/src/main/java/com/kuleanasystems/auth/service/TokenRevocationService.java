package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.config.CacheConfig;
import com.kuleanasystems.auth.entity.RevokedToken;
import com.kuleanasystems.auth.repository.RevokedTokenRepository;
import com.kuleanasystems.security.TokenRevocationChecker;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Date;

@Service
@RequiredArgsConstructor
public class TokenRevocationService implements TokenRevocationChecker {

    private final TokenBlacklistService tokenBlacklistService;
    private final UserAuthCacheService userAuthCacheService;
    private final RevokedTokenRepository revokedTokenRepository;
    private final CacheManager cacheManager;

    @Transactional
    public void revokeToken(String token, OffsetDateTime expiresAt) {
        if (token == null || token.isBlank()) {
            return;
        }
        tokenBlacklistService.blacklist(token);
        Cache lookupCache = cacheManager != null ? cacheManager.getCache(CacheConfig.TOKEN_REVOCATION_LOOKUP_CACHE) : null;
        if (lookupCache != null) {
            lookupCache.put(token, Boolean.TRUE);
        }
        if (!revokedTokenRepository.existsByToken(token)) {
            RevokedToken revokedToken = RevokedToken.builder()
                    .token(token)
                    .revokedAt(OffsetDateTime.now())
                    .expiresAt(expiresAt)
                    .build();
            revokedTokenRepository.save(revokedToken);
        }
    }

    @Override
    public boolean isRevoked(String token, String username, Date issuedAt) {
        if (username != null && issuedAt != null && userAuthCacheService.isTokenStale(username, issuedAt)) {
            return true;
        }
        if (token == null || token.isBlank()) {
            return false;
        }
        if (tokenBlacklistService.isBlacklisted(token)) {
            return true;
        }

        Cache lookupCache = cacheManager != null ? cacheManager.getCache(CacheConfig.TOKEN_REVOCATION_LOOKUP_CACHE) : null;
        if (lookupCache != null) {
            Boolean cached = lookupCache.get(token, Boolean.class);
            if (cached != null) {
                return cached;
            }
        }

        boolean revokedInDb = revokedTokenRepository.existsByToken(token);
        if (revokedInDb) {
            tokenBlacklistService.blacklist(token);
        }
        if (lookupCache != null) {
            lookupCache.put(token, revokedInDb);
        }
        return revokedInDb;
    }
}
