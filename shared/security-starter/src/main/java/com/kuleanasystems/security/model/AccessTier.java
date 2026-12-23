package com.kuleanasystems.security.model;

/**
 * Canonical per-sub-app access tiers.
 *
 * <p>Operational hierarchy: {@code VIEWER < OPERATOR < MANAGER < APPROVER < ORG_ADMIN}.
 * {@link #AUDITOR} is a segregated read-only audit tier: it satisfies {@link #VIEWER} and
 * {@link #AUDITOR}, and never satisfies operational or mutating tiers ({@link #OPERATOR},
 * {@link #MANAGER}, {@link #APPROVER}, {@link #ORG_ADMIN}).</p>
 */
public enum AccessTier {
    VIEWER(1),
    OPERATOR(2),
    MANAGER(3),
    APPROVER(4),
    AUDITOR(0),
    ORG_ADMIN(5);

    private final int operationalRank;

    AccessTier(int operationalRank) {
        this.operationalRank = operationalRank;
    }

    public int getOperationalRank() {
        return operationalRank;
    }

    public boolean isAuditOnly() {
        return this == AUDITOR;
    }

    /**
     * Returns {@code true} if holding {@code this} tier satisfies the required {@code min} tier.
     */
    public boolean satisfies(AccessTier min) {
        if (min == null) {
            return true;
        }
        if (this == min) {
            return true;
        }
        if (this == AUDITOR) {
            return min == VIEWER;
        }
        if (min == AUDITOR) {
            return this == ORG_ADMIN;
        }
        return this.operationalRank >= min.operationalRank;
    }

    public static AccessTier fromString(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("AccessTier value must not be null or blank");
        }
        return AccessTier.valueOf(value.trim().toUpperCase());
    }
}
