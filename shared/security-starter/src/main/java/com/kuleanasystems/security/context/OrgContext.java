package com.kuleanasystems.security.context;

import com.kuleanasystems.security.model.AccessLevel;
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
 * Immutable per-request security and tenant context derived from a verified RS256 JWT.
 */
public record OrgContext(
        UUID userId,
        String username,
        UUID activeOrgId,
        boolean actAs,
        boolean superAdmin,
        Set<PlatformRole> platformRoles,
        Map<SubApp, AccessTier> appTiers,
        List<AssetGrant> assetGrants
) {
    public OrgContext {
        platformRoles = (platformRoles == null || platformRoles.isEmpty())
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(platformRoles));
        appTiers = (appTiers == null || appTiers.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new EnumMap<>(appTiers));
        assetGrants = (assetGrants == null || assetGrants.isEmpty())
                ? List.of()
                : List.copyOf(assetGrants);
    }

    public boolean hasPlatformRole(PlatformRole role) {
        return role != null && platformRoles.contains(role);
    }

    public boolean isPlatformMode() {
        return superAdmin && activeOrgId == null;
    }

    public AccessTier getTier(SubApp app) {
        if (app == null) {
            return null;
        }
        return appTiers.get(app);
    }

    public boolean hasTier(SubApp app, AccessTier minTier) {
        if (superAdmin) {
            return true;
        }
        AccessTier granted = getTier(app);
        return granted != null && granted.satisfies(minTier);
    }

    public boolean hasAssetLevel(SubApp app, String resourceType, UUID resourceId, AccessLevel minLevel) {
        if (minLevel == null || minLevel == AccessLevel.NONE) {
            return true;
        }
        if (superAdmin) {
            return true;
        }
        if (app == null || resourceType == null || resourceType.isBlank()) {
            return false;
        }
        String appCode = app.getCode();
        return assetGrants.stream()
                .filter(g -> g.matches(appCode, resourceType, resourceId))
                .anyMatch(g -> g.satisfies(minLevel));
    }

    public boolean hasAnyAssetLevel(SubApp app, String resourceType, AccessLevel minLevel) {
        if (minLevel == null || minLevel == AccessLevel.NONE) {
            return true;
        }
        if (superAdmin) {
            return true;
        }
        if (app == null || resourceType == null || resourceType.isBlank()) {
            return false;
        }
        String appCode = app.getCode();
        return assetGrants.stream()
                .filter(g -> appCode.equalsIgnoreCase(g.app()) && resourceType.equalsIgnoreCase(g.resourceType()))
                .anyMatch(g -> g.satisfies(minLevel));
    }
}
