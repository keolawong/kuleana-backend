package com.kuleanasystems.security.model;

import java.util.UUID;

/**
 * Compact resource/asset grant embedded inside an access JWT and {@code OrgContext}.
 *
 * @param app          lowercase sub-app code (e.g. {@code "tracker"}, {@code "assets"})
 * @param resourceType logical resource type (e.g. {@code "project"}, {@code "warehouse"})
 * @param resourceId   specific resource UUID, or {@code null} for wildcard access to the type within the org
 * @param level        granted {@link AccessLevel}
 */
public record AssetGrant(
        String app,
        String resourceType,
        UUID resourceId,
        AccessLevel level
) {
    public AssetGrant {
        if (app != null) {
            app = app.trim().toLowerCase();
        }
        if (resourceType != null) {
            resourceType = resourceType.trim().toLowerCase();
        }
        if (level == null) {
            level = AccessLevel.NONE;
        }
    }

    public boolean matches(String targetApp, String targetResourceType, UUID targetResourceId) {
        if (app == null || targetApp == null || !app.equalsIgnoreCase(targetApp.trim())) {
            return false;
        }
        if (resourceType == null || targetResourceType == null || !resourceType.equalsIgnoreCase(targetResourceType.trim())) {
            return false;
        }
        // Wildcard grant (resourceId == null) matches any resource of that type within the active org
        return this.resourceId == null || this.resourceId.equals(targetResourceId);
    }

    public boolean satisfies(AccessLevel minLevel) {
        return level.satisfies(minLevel);
    }
}
