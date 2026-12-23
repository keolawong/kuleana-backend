package com.kuleanasystems.security;

import java.time.Instant;
import java.util.UUID;

/**
 * Mandatory hook for checking whether a JWT token or user session has been revoked.
 *
 * <p>Services must provide a persistent/cache-backed {@link TokenRevocationChecker} bean,
 * or explicitly opt into a no-op checker via {@code security.revocation.allow-noop=true}.</p>
 */
@FunctionalInterface
public interface TokenRevocationChecker {

    /**
     * Returns {@code true} if the given token or session should be rejected.
     *
     * @param userId   subject user UUID
     * @param jti      unique JWT ID claim
     * @param issuedAt token issued-at timestamp
     * @return {@code true} if revoked, {@code false} otherwise
     */
    boolean isRevoked(UUID userId, String jti, Instant issuedAt);
}
