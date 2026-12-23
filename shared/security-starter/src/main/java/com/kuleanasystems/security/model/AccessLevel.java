package com.kuleanasystems.security.model;

/**
 * Canonical granular resource/asset access levels.
 */
public enum AccessLevel {
    NONE(0),
    READ(1),
    WRITE(2),
    MANAGE(3),
    APPROVE(4),
    ADMIN(5);

    private final int rank;

    AccessLevel(int rank) {
        this.rank = rank;
    }

    public int getRank() {
        return rank;
    }

    /**
     * Returns {@code true} if holding {@code this} level satisfies the required {@code min} level.
     */
    public boolean satisfies(AccessLevel min) {
        if (min == null) {
            return true;
        }
        return this.rank >= min.rank;
    }

    public static AccessLevel fromString(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("AccessLevel value must not be null or blank");
        }
        return AccessLevel.valueOf(value.trim().toUpperCase());
    }
}
