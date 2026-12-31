package com.kahua.tracker.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Write-time PII and secret redactor for audit ledger JSON payloads.
 */
public final class PiiRedactor {

    private static final String REDACTED = "[REDACTED]";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String DEFAULT_DEV_HMAC_KEY = "kuleana-dev-audit-ip-hmac-key-change-in-prod";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static volatile String configuredIpHmacKey;

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "pwd", "secret", "clientsecret", "client_secret",
            "token", "accesstoken", "access_token", "refreshtoken", "refresh_token",
            "apikey", "api_key", "authorization", "cookie", "set-cookie",
            "ssn", "socialsecurity", "social_security", "taxid", "tax_id",
            "email", "emailaddress", "email_address",
            "phone", "phonenumber", "phone_number", "mobile",
            "creditcard", "credit_card", "cardnumber", "card_number", "cvv", "cvc",
            "bankaccount", "bank_account", "routingnumber", "routing_number",
            "dob", "dateofbirth", "date_of_birth", "address",
            "firstname", "first_name", "lastname", "last_name", "fullname", "full_name", "name",
            "guardian", "minor", "signature", "esign",
            "emergencycontact", "emergency_contact", "notes"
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

    public static void configureIpHmacKey(String key) {
        configuredIpHmacKey = (key == null || key.isBlank()) ? null : key.trim();
    }

    public static String redactIp(String rawIp) {
        if (rawIp == null || rawIp.isBlank()) {
            return null;
        }
        String key = resolveIpHmacKey();
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            byte[] digest = mac.doFinal(rawIp.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 for IP redaction", e);
        }
    }

    private static String resolveIpHmacKey() {
        if (configuredIpHmacKey != null && !configuredIpHmacKey.isBlank()) {
            return configuredIpHmacKey;
        }
        String envKey = System.getenv("AUDIT_IP_HMAC_KEY");
        if (envKey != null && !envKey.isBlank()) {
            return envKey.trim();
        }
        String propKey = System.getProperty("AUDIT_IP_HMAC_KEY");
        if (propKey != null && !propKey.isBlank()) {
            return propKey.trim();
        }
        return DEFAULT_DEV_HMAC_KEY;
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
