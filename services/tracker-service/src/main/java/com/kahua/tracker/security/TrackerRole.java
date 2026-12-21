package com.kahua.tracker.security;

import java.util.EnumSet;
import java.util.Set;

/**
 * Canonical role definitions for tracker-service RBAC.
 * Replaces legacy case-variant authority matching with a single canonical enum.
 */
public enum TrackerRole {
    VIEWER(EnumSet.of(
            TrackerPermission.PROCESS_READ,
            TrackerPermission.CONTROL_READ,
            TrackerPermission.DEFINITION_READ
    )),
    OPERATOR(EnumSet.of(
            TrackerPermission.PROCESS_READ,
            TrackerPermission.PROCESS_WRITE,
            TrackerPermission.PROCESS_TRANSITION,
            TrackerPermission.PROCESS_OVERRIDE_REQUEST,
            TrackerPermission.CONTROL_READ,
            TrackerPermission.DEFINITION_READ,
            TrackerPermission.INGEST_WRITE
    )),
    CONTROL_APPROVER(EnumSet.of(
            TrackerPermission.PROCESS_READ,
            TrackerPermission.CONTROL_READ,
            TrackerPermission.APPROVAL_DECIDE,
            TrackerPermission.DEFINITION_READ
    )),
    AUDITOR(EnumSet.of(
            TrackerPermission.PROCESS_READ,
            TrackerPermission.CONTROL_READ,
            TrackerPermission.DEFINITION_READ,
            TrackerPermission.AUDIT_READ,
            TrackerPermission.AUDIT_VERIFY,
            TrackerPermission.AUDIT_EXPORT
    )),
    ADMIN(EnumSet.of(
            TrackerPermission.PROCESS_READ,
            TrackerPermission.PROCESS_WRITE,
            TrackerPermission.PROCESS_TRANSITION,
            TrackerPermission.PROCESS_OVERRIDE_REQUEST,
            TrackerPermission.CONTROL_READ,
            TrackerPermission.CONTROL_MANAGE,
            TrackerPermission.DEFINITION_READ,
            TrackerPermission.DEFINITION_MANAGE,
            TrackerPermission.INGEST_WRITE
            // Intentionally excludes AUDIT_MUTATE (does not exist) and keeps APPROVAL_DECIDE separate
            // unless explicitly granted CONTROL_APPROVER (four-eyes / SoD).
    ));

    private final Set<TrackerPermission> permissions;

    TrackerRole(Set<TrackerPermission> permissions) {
        this.permissions = EnumSet.copyOf(permissions);
    }

    public Set<TrackerPermission> getPermissions() {
        return permissions;
    }

    public boolean hasPermission(TrackerPermission permission) {
        return permissions.contains(permission);
    }

    /**
     * Maps a raw JWT authority string (possibly prefixed with ROLE_ and mixed case)
     * into a canonical {@link TrackerRole}, or null if unrecognized.
     */
    public static TrackerRole fromAuthority(String rawAuthority) {
        if (rawAuthority == null || rawAuthority.isBlank()) {
            return null;
        }
        String clean = rawAuthority.trim().toUpperCase();
        if (clean.startsWith("ROLE_")) {
            clean = clean.substring(5);
        }
        return switch (clean) {
            case "VIEWER", "ASSET-READ", "ASSET_READ" -> VIEWER;
            case "OPERATOR", "EDITOR", "ASSET-WRITE", "ASSET_WRITE" -> OPERATOR;
            case "CONTROL_APPROVER", "APPROVER" -> CONTROL_APPROVER;
            case "AUDITOR" -> AUDITOR;
            case "ADMIN", "SUPERADMIN" -> ADMIN;
            default -> null;
        };
    }
}
