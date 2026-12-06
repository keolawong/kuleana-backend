package com.kahua.tournament.service;

import com.kahua.tournament.entity.MatchOrHeat;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * Normalizes legacy/BracketService match participant payloads (competitor1Name/competitor2Name)
 * into the canonical red/blue structure expected by ScoreMutationService and the Ringside UI.
 */
public final class MatchParticipantsHelper {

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

    private static boolean hasDisplayName(ObjectNode root, String side) {
        JsonNode node = root.get(side);
        return node != null && node.isObject() && node.hasNonNull("publicDisplayName")
            && !node.get("publicDisplayName").asString("").isBlank();
    }

    private static ObjectNode buildSideNode(ObjectMapper mapper, String personId, String name, String fallback) {
        ObjectNode node = mapper.createObjectNode();
        String resolvedName = (name != null && !name.isBlank()) ? name : fallback;
        if (personId != null && !personId.isBlank()) {
            node.put("personId", personId);
        }
        node.put("publicDisplayName", resolvedName);
        node.put("club", "");
        node.put("score", 0);
        node.put("warnings", 0);
        return node;
    }
}
