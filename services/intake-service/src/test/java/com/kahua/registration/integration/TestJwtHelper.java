package com.kahua.registration.integration;

import com.kuleanasystems.security.jwt.JwtTokenProvider;
import com.kuleanasystems.security.jwt.TokenClaims;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shared RS256 JWT factory for intake-service integration tests using the Spring context's
 * ephemeral {@link JwtTokenProvider}.
 */
final class TestJwtHelper {

    private TestJwtHelper() {
    }

    static String token(JwtTokenProvider jwtTokenProvider, String username, String role, UUID orgId) {
        String normalized = role == null ? "USER" : role.trim().toUpperCase(Locale.ROOT);
        if (normalized.startsWith("ROLE_")) {
            normalized = normalized.substring(5);
        }

        UUID userId = UUID.nameUUIDFromBytes(username.getBytes(StandardCharsets.UTF_8));

        TokenClaims claims = switch (normalized) {
            case "SUPERADMIN", "SUPER_ADMIN", "KULE_SUPER_ADMIN" -> new TokenClaims(
                    userId,
                    username,
                    orgId,
                    false,
                    true,
                    Set.of(PlatformRole.KULE_SUPER_ADMIN),
                    Map.of(SubApp.INTAKE, AccessTier.ORG_ADMIN),
                    List.of()
            );
            case "ADMIN", "ORG_ADMIN" -> new TokenClaims(
                    userId,
                    username,
                    orgId,
                    false,
                    false,
                    Set.of(PlatformRole.ORG_ADMIN),
                    Map.of(SubApp.INTAKE, AccessTier.ORG_ADMIN),
                    List.of()
            );
            case "OWNER" -> new TokenClaims(
                    userId,
                    username,
                    orgId,
                    false,
                    false,
                    Set.of(PlatformRole.APP_USER),
                    Map.of(SubApp.INTAKE, AccessTier.MANAGER),
                    List.of()
            );
            default -> new TokenClaims(
                    userId,
                    username,
                    orgId,
                    false,
                    false,
                    Set.of(PlatformRole.APP_USER),
                    Map.of(),
                    List.of()
            );
        };

        return jwtTokenProvider.generateToken(claims);
    }

    static String bearer(JwtTokenProvider jwtTokenProvider, String username, String role, UUID orgId) {
        return "Bearer " + token(jwtTokenProvider, username, role, orgId);
    }
}
