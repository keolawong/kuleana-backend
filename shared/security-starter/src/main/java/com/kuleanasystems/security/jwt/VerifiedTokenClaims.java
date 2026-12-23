package com.kuleanasystems.security.jwt;

import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable representation of claims verified from a Kuleana RS256 access JWT.
 */
public record VerifiedTokenClaims(
        UUID userId,
        String username,
        UUID activeOrgId,
        boolean actAs,
        boolean superAdmin,
        Set<PlatformRole> platformRoles,
        Map<SubApp, AccessTier> apps,
        List<AssetGrant> assetGrants,
        Instant issuedAt,
        Instant expiresAt,
        String jti,
        String keyId
) {
    public VerifiedTokenClaims {
        platformRoles = (platformRoles == null || platformRoles.isEmpty())
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(platformRoles));
        apps = (apps == null || apps.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new EnumMap<>(apps));
        assetGrants = (assetGrants == null || assetGrants.isEmpty())
                ? List.of()
                : List.copyOf(assetGrants);
    }

    public OrgContext toOrgContext() {
        return new OrgContext(
                userId,
                username,
                activeOrgId,
                actAs,
                superAdmin,
                platformRoles,
                apps,
                assetGrants
        );
    }
}
