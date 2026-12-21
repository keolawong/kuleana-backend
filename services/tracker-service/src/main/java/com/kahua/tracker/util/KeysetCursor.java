package com.kahua.tracker.util;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque Base64URL keyset pagination cursor encoding {@code (timestamp, id)}.
 * Eliminates OFFSET queries across all v2 list, children, and audit endpoints.
 */
public record KeysetCursor(OffsetDateTime timestamp, UUID id) {

    public static String encode(OffsetDateTime timestamp, UUID id) {
        if (timestamp == null || id == null) {
            return null;
        }
        String raw = timestamp.toString() + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static KeysetCursor decode(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token.trim()), StandardCharsets.UTF_8);
            int sep = raw.indexOf('|');
            if (sep <= 0 || sep >= raw.length() - 1) {
                throw new IllegalArgumentException("Malformed pagination cursor");
            }
            OffsetDateTime ts = OffsetDateTime.parse(raw.substring(0, sep));
            UUID id = UUID.fromString(raw.substring(sep + 1));
            return new KeysetCursor(ts, id);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid pagination cursor", e);
        }
    }
}
