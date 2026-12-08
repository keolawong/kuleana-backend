package com.kahua.tournament.service;

import com.kahua.tournament.entity.MatchOrHeat;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

/**
 * Normalizes legacy/BracketService match participant payloads (competitor1Name/competitor2Name)
 * into the canonical red/blue structure expected by ScoreMutationService and the Ringside UI,
 * and sanitizes participant payloads for public unauthenticated endpoints.
 */
public final class MatchParticipantsHelper {

    private static final List<String> PII_FIELDS = List.of(
        "firstName", "lastName", "displayName", "fullName", "email",
        "dateOfBirth", "dob", "weight", "height", "city", "state", "membershipId"
    );

    private MatchParticipantsHelper() {}

    public static boolean normalizeMatch(MatchOrHeat match, ObjectMapper objectMapper) {
        boolean changed = false;
        boolean isByeMatch = "BYE".equalsIgnoreCase(match.getStatus());

        ObjectNode root = match.getParticipantsJson() != null && match.getParticipantsJson().isObject()
            ? (ObjectNode) match.getParticipantsJson().deepCopy()
            : objectMapper.createObjectNode();

        if (!hasDisplayName(root, "red")) {
            String fallback = (isByeMatch && match.getRoundNumber() == 1) ? "BYE" : "TBD";
            root.set("red", buildSideNode(
                objectMapper,
                root.path("competitor1Id").asString(null),
                root.path("competitor1Name").asString(null),
                root.path("competitor1Club").asString(""),
                fallback
            ));
            changed = true;
        }

        if (!hasDisplayName(root, "blue")) {
            String fallback = (isByeMatch && match.getRoundNumber() == 1) ? "BYE" : "TBD";
            root.set("blue", buildSideNode(
                objectMapper,
                root.path("competitor2Id").asString(null),
                root.path("competitor2Name").asString(null),
                root.path("competitor2Club").asString(""),
                fallback
            ));
            changed = true;
        }

        if (changed) {
            match.setParticipantsJson(root);
        }

        if (match.getClockStateJson() == null || !match.getClockStateJson().has("remainingMs")) {
            match.setClockStateJson(objectMapper.valueToTree(Map.of(
                "clockStatus", "PAUSED",
                "remainingMs", 120000,
                "round", 1,
                "totalRounds", 2
            )));
            changed = true;
        }

        if (isByeMatch) {
            match.setStatus("COMPLETED");
            changed = true;
        }

        return changed;
    }

    public static JsonNode sanitizeForPublic(JsonNode participantsJson, ObjectMapper objectMapper) {
        if (participantsJson == null || !participantsJson.isObject()) {
            return objectMapper.createObjectNode();
        }
        ObjectNode root = (ObjectNode) participantsJson.deepCopy();
        stripPiiFields(root);

        maskRootName(root, "competitor1Name");
        maskRootName(root, "competitor2Name");
        sanitizeSide(root, "red");
        sanitizeSide(root, "blue");
        return root;
    }

    private static void maskRootName(ObjectNode root, String field) {
        if (root.hasNonNull(field)) {
            String raw = root.get(field).asString("");
            if (!raw.isBlank()) {
                root.put(field, PublicNameFormatter.toPublicDisplayName(raw));
            }
        }
    }

    private static void sanitizeSide(ObjectNode root, String side) {
        JsonNode node = root.get(side);
        if (node != null && node.isObject()) {
            ObjectNode sideObj = (ObjectNode) node;
            if (sideObj.hasNonNull("publicDisplayName")) {
                String raw = sideObj.get("publicDisplayName").asString("");
                if (!raw.isBlank()) {
                    sideObj.put("publicDisplayName", PublicNameFormatter.toPublicDisplayName(raw));
                }
            }
            stripPiiFields(sideObj);
        }
    }

    private static void stripPiiFields(ObjectNode node) {
        for (String field : PII_FIELDS) {
            node.remove(field);
        }
    }

    private static boolean hasDisplayName(ObjectNode root, String side) {
        JsonNode node = root.get(side);
        return node != null && node.isObject() && node.hasNonNull("publicDisplayName")
            && !node.get("publicDisplayName").asString("").isBlank();
    }

    private static ObjectNode buildSideNode(ObjectMapper mapper, String personId, String name, String club, String fallback) {
        ObjectNode node = mapper.createObjectNode();
        String resolvedName = (name != null && !name.isBlank()) ? name : fallback;
        if (personId != null && !personId.isBlank()) {
            node.put("personId", personId);
        }
        node.put("publicDisplayName", resolvedName);
        node.put("club", club != null ? club : "");
        node.put("score", 0);
        node.put("warnings", 0);
        return node;
    }
}
