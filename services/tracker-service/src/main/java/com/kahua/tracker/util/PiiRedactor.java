package com.kahua.tracker.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Write-time PII and secret redactor for audit ledger JSON payloads.
 */
public final class PiiRedactor {

    private static final String REDACTED = "[REDACTED]";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "pwd", "secret", "clientsecret", "client_secret",
            "token", "accesstoken", "access_token", "refreshtoken", "refresh_token",
            "apikey", "api_key", "authorization", "cookie", "set-cookie",
            "ssn", "socialsecurity", "social_security", "taxid", "tax_id",
            "email", "emailaddress", "email_address",
            "phone", "phonenumber", "phone_number", "mobile",
            "creditcard", "credit_card", "cardnumber", "card_number", "cvv", "cvc",
            "bankaccount", "bank_account", "routingnumber", "routing_number",
            "dob", "dateofbirth", "date_of_birth", "address"
    );

    private PiiRedactor() {}

    public static JsonNode redact(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode copy = MAPPER.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                if (isSensitiveKey(key)) {
                    copy.put(key, REDACTED);
                } else {
                    copy.set(key, redact(entry.getValue()));
                }
            }
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = MAPPER.createArrayNode();
            for (JsonNode child : node) {
                copy.add(redact(child));
            }
            return copy;
        }
        return node.deepCopy();
    }

    public static String redactIp(String rawIp) {
        if (rawIp == null || rawIp.isBlank()) {
            return null;
        }
        return CanonicalJson.sha256Hex(rawIp.trim()).substring(0, 16);
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String lower = key.trim().toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEYS.contains(lower)) {
            return true;
        }
        String compact = lower.replace("-", "").replace("_", "");
        return SENSITIVE_KEYS.contains(compact)
                || lower.contains("password")
                || lower.contains("secret")
                || lower.contains("token")
                || lower.contains("apikey");
    }
}
