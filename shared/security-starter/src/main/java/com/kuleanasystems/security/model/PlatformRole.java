package com.kuleanasystems.security.model;

/**
 * Canonical platform-level roles for Kuleana Systems.
 */
public enum PlatformRole {
    KULE_SUPER_ADMIN,
    PLATFORM_AUDITOR,
    ORG_ADMIN,
    APP_USER,
    SERVICE;

    public String asAuthority() {
        return "ROLE_" + name();
    }

    public static PlatformRole fromString(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("PlatformRole value must not be null or blank");
        }
        String normalized = value.trim().toUpperCase();
        if (normalized.startsWith("ROLE_")) {
            normalized = normalized.substring(5);
        }
        return PlatformRole.valueOf(normalized);
    }
}
