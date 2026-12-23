package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.entity.User;
import com.kuleanasystems.auth.repository.RefreshTokenRepository;
import com.kuleanasystems.auth.repository.UserRepository;
import com.kuleanasystems.security.TokenRevocationChecker;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Persistent {@link TokenRevocationChecker} backed by {@code auth.users.tokens_valid_after}.
 *
 * <p>Whenever a user's group memberships or permissions are revoked, bump
 * {@code tokens_valid_after} to immediately invalidate all previously minted JWTs.</p>
 */
@Component
@RequiredArgsConstructor
public class UserTokenRevocationChecker implements TokenRevocationChecker {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;

    @Override
    @Transactional(readOnly = true)
    public boolean isRevoked(UUID userId, String jti, Instant issuedAt) {
        if (userId == null || issuedAt == null) {
            return true;
        }
        return userRepository.findById(userId)
                .map(user -> {
                    if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
                        return true;
                    }
                    OffsetDateTime validAfter = user.getTokensValidAfter();
                    if (validAfter == null) {
                        return false;
                    }
                    // Reject tokens issued strictly before tokens_valid_after
                    return issuedAt.isBefore(validAfter.toInstant());
                })
                .orElse(true);
    }

    @Transactional
    public void revokeAllUserTokens(UUID userId) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        userRepository.findById(userId).ifPresent(user -> {
            user.setTokensValidAfter(now);
            userRepository.save(user);
        });
        refreshTokenRepository.findByUserIdAndRevokedAtIsNull(userId).forEach(rt -> {
            rt.setRevokedAt(now);
            refreshTokenRepository.save(rt);
        });
    }

    @Transactional
    public void revokeAllUsersInGroup(Iterable<UUID> userIds) {
        for (UUID userId : userIds) {
            revokeAllUserTokens(userId);
        }
    }
}
