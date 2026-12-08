package com.kahua.tournament.service;

public final class PublicNameFormatter {

    private PublicNameFormatter() {}

    public static String toPublicDisplayName(String firstName, String lastName) {
        String first = firstName != null ? firstName.trim() : "";
        String last = lastName != null ? lastName.trim() : "";
        if (first.isEmpty() && last.isEmpty()) {
            return "Competitor";
        }
        if (first.isEmpty()) {
            return Character.toUpperCase(last.charAt(0)) + ".";
        }
        if (last.isEmpty()) {
            return first;
        }
        return first + " " + Character.toUpperCase(last.charAt(0)) + ".";
    }

    public static String toPublicDisplayName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return "Competitor";
        }
        String trimmed = fullName.trim();
        if ("BYE".equalsIgnoreCase(trimmed) || "TBD".equalsIgnoreCase(trimmed)) {
            return trimmed.toUpperCase();
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length == 1) {
            return parts[0];
        }
        String last = parts[parts.length - 1];
        if (last.length() == 2 && last.endsWith(".")) {
            // Already masked as "First L."
            return parts[0] + " " + Character.toUpperCase(last.charAt(0)) + ".";
        }
        return parts[0] + " " + Character.toUpperCase(last.charAt(0)) + ".";
    }
}
