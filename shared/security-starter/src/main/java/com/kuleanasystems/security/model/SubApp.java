package com.kuleanasystems.security.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * Canonical Kuleana sub-applications with stable lowercase codes.
 */
public enum SubApp {
    ACCESS("access"),
    TRACKER("tracker"),
    ASSETS("assets"),
    INTAKE("intake"),
    RINGSIDE("ringside");

    private final String code;

    SubApp(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static Optional<SubApp> findByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        String normalized = code.trim().toLowerCase();
        return Arrays.stream(values())
                .filter(app -> app.code.equals(normalized) || app.name().equalsIgnoreCase(normalized))
                .findFirst();
    }

    public static SubApp fromCode(String code) {
        return findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException("Unknown SubApp code: " + code));
    }
}
