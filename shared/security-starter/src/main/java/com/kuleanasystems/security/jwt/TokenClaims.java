package com.kuleanasystems.security.jwt;

import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Input payload for signing a Kuleana RS256 access JWT.
 */
public record TokenClaims(
        UUID userId,
        String username,
        UUID activeOrgId,
        boolean actAs,
        boolean superAdmin,
        Set<PlatformRole> platformRoles,
        Map<SubApp, AccessTier> apps,
        List<AssetGrant> assetGrants
) {
    public TokenClaims {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be null or blank");
        }
        if (!superAdmin && activeOrgId == null) {
            throw new IllegalArgumentException("activeOrgId may only be null for Kule Super Admin platform mode");
        }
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
}
