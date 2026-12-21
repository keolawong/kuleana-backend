package com.kahua.tracker.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Deterministic canonical JSON serializer and SHA-256 / Merkle root helper
 * used for audit hash chaining and approval payload binding.
 */
public final class CanonicalJson {

    private static final ObjectMapper CANONICAL_MAPPER = new ObjectMapper()
            .findAndRegisterModules()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);

    private CanonicalJson() {}

    public static String serialize(Object value) {
        if (value == null) {
            return "null";
        }
        try {
            JsonNode tree = (value instanceof JsonNode node) ? node : CANONICAL_MAPPER.valueToTree(value);
            Object normalized = normalizeNode(tree);
            return CANONICAL_MAPPER.writeValueAsString(normalized);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize canonical JSON", e);
        }
    }

    private static Object normalizeNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isObject()) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            node.fields().forEachRemaining(entry -> sorted.put(entry.getKey(), normalizeNode(entry.getValue())));
            return sorted;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>(node.size());
            for (JsonNode child : node) {
                list.add(normalizeNode(child));
            }
            return list;
        }
        if (node.isBoolean()) return node.booleanValue();
        if (node.isNumber()) return node.numberValue();
        return node.asText();
    }

    public static byte[] sha256Bytes(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) {
                if (part != null) {
                    md.update(part);
                }
            }
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static byte[] sha256Bytes(String input) {
        return sha256Bytes(input == null ? new byte[0] : input.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(String input) {
        return toHex(sha256Bytes(input));
    }

    public static String toHex(byte[] bytes) {
        if (bytes == null) return null;
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * Computes a binary Merkle root over an ordered list of leaf hashes.
     * Returns SHA-256("") when empty.
     */
    public static byte[] merkleRoot(List<byte[]> leafHashes) {
        if (leafHashes == null || leafHashes.isEmpty()) {
            return sha256Bytes(new byte[0]);
        }
        List<byte[]> level = new ArrayList<>(leafHashes);
        while (level.size() > 1) {
            List<byte[]> next = new ArrayList<>((level.size() + 1) / 2);
            for (int i = 0; i < level.size(); i += 2) {
                byte[] left = level.get(i);
                byte[] right = (i + 1 < level.size()) ? level.get(i + 1) : left;
                next.add(sha256Bytes(left, right));
            }
            level = next;
        }
        return level.get(0);
    }

    /**
     * Computes the chained audit hash: {@code SHA-256(prevHash || canonicalJson)}.
     */
    public static byte[] chainHash(byte[] prevHash, String canonicalEventJson) {
        byte[] prefix = (prevHash != null) ? prevHash : new byte[32];
        return sha256Bytes(prefix, canonicalEventJson.getBytes(StandardCharsets.UTF_8));
    }
}
