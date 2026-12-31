package com.kahua.tracker.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PiiRedactorTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        PiiRedactor.configureIpHmacKey(null);
    }

    @Test
    void redact_masksExtendedSensitiveKeysAndPreservesSafeFields() {
        ObjectNode node = mapper.createObjectNode();
        node.put("userId", "uuid-123");
        node.put("firstName", "Jane");
        node.put("last_name", "Doe");
        node.put("fullName", "Jane Doe");
        node.put("name", "Jane");
        node.put("guardian", "Parent Name");
        node.put("minor", true);
        node.put("signature", "base64sig");
        node.put("esign", "signed-blob");
        node.put("emergencyContact", "555-0100");
        node.put("notes", "Free text PII note");
        node.put("status", "ACTIVE");

        JsonNode redacted = PiiRedactor.redact(node);

        assertEquals("uuid-123", redacted.get("userId").asText());
        assertEquals("ACTIVE", redacted.get("status").asText());
        assertEquals("[REDACTED]", redacted.get("firstName").asText());
        assertEquals("[REDACTED]", redacted.get("last_name").asText());
        assertEquals("[REDACTED]", redacted.get("fullName").asText());
        assertEquals("[REDACTED]", redacted.get("name").asText());
        assertEquals("[REDACTED]", redacted.get("guardian").asText());
        assertEquals("[REDACTED]", redacted.get("minor").asText());
        assertEquals("[REDACTED]", redacted.get("signature").asText());
        assertEquals("[REDACTED]", redacted.get("esign").asText());
        assertEquals("[REDACTED]", redacted.get("emergencyContact").asText());
        assertEquals("[REDACTED]", redacted.get("notes").asText());
    }

    @Test
    void redactIp_usesKeyedHmacSha256() {
        assertNull(PiiRedactor.redactIp(null));
        assertNull(PiiRedactor.redactIp("   "));

        PiiRedactor.configureIpHmacKey("key-alpha");
        String hashA1 = PiiRedactor.redactIp("192.168.1.10");
        String hashA2 = PiiRedactor.redactIp(" 192.168.1.10 ");
        assertEquals(hashA1, hashA2);
        assertEquals(32, hashA1.length());
        assertNotEquals(CanonicalJson.sha256Hex("192.168.1.10").substring(0, 32), hashA1);

        PiiRedactor.configureIpHmacKey("key-beta");
        String hashB = PiiRedactor.redactIp("192.168.1.10");
        assertNotEquals(hashA1, hashB);
    }
}
