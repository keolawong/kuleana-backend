package com.kahua.tracker.util;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KeysetCursorAndUtilTest {

    @Test
    void keysetCursor_roundTripsAndRejectsMalformed() {
        OffsetDateTime ts = OffsetDateTime.parse("2026-12-19T16:00:00Z");
        UUID id = UuidV7.generate();
        String token = KeysetCursor.encode(ts, id);

        KeysetCursor decoded = KeysetCursor.decode(token);
        assertNotNull(decoded);
        assertEquals(ts.toInstant(), decoded.timestamp().toInstant());
        assertEquals(id, decoded.id());

        assertNull(KeysetCursor.decode(null));
        assertNull(KeysetCursor.decode("   "));
        assertThrows(IllegalArgumentException.class, () -> KeysetCursor.decode("not-a-valid-cursor"));
    }

    @Test
    void uuidV7_isVersion7AndTimeOrdered() {
        UUID first = UuidV7.generate();
        UUID second = UuidV7.generate();
        assertEquals(7, first.version());
        assertEquals(7, second.version());
        assertTrue(first.compareTo(second) < 0);
        assertFalse(UuidV7.toLtreeLabel(first).contains("-"));
    }

    @Test
    void canonicalJson_sortsKeysDeterministically() {
        String a = CanonicalJson.serialize(Map.of("z", 1, "a", 2));
        String b = CanonicalJson.serialize(Map.of("a", 2, "z", 1));
        assertEquals(a, b);
        assertEquals(CanonicalJson.sha256Hex(a), CanonicalJson.sha256Hex(b));
    }
}
