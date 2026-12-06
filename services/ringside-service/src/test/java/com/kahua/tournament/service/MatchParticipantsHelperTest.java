package com.kahua.tournament.service;

import com.kahua.tournament.entity.MatchOrHeat;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;

class MatchParticipantsHelperTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void normalizeMatch_mapsLegacyCompetitorNamesToRedAndBlue() {
        ObjectNode legacy = objectMapper.createObjectNode();
        legacy.put("competitor1Id", "11111111-1111-1111-1111-111111111111");
        legacy.put("competitor1Name", "Alice Kim");
        legacy.put("competitor2Id", "22222222-2222-2222-2222-222222222222");
        legacy.put("competitor2Name", "Bob Lee");

        MatchOrHeat match = MatchOrHeat.builder()
            .roundNumber(1)
            .positionInRound(1)
            .status("PENDING")
            .participantsJson(legacy)
            .clockStateJson(objectMapper.createObjectNode())
            .build();

        assertTrue(MatchParticipantsHelper.normalizeMatch(match, objectMapper));
        assertEquals("Alice Kim", match.getParticipantsJson().path("red").path("publicDisplayName").asString());
        assertEquals("Bob Lee", match.getParticipantsJson().path("blue").path("publicDisplayName").asString());
        assertEquals(120000, match.getClockStateJson().path("remainingMs").asInt());
    }

    @Test
    void normalizeMatch_handlesRound1ByeAndMarksCompleted() {
        ObjectNode legacy = objectMapper.createObjectNode();
        legacy.put("competitor1Id", "11111111-1111-1111-1111-111111111111");
        legacy.put("competitor1Name", "Alice Kim");

        MatchOrHeat match = MatchOrHeat.builder()
            .roundNumber(1)
            .positionInRound(2)
            .status("BYE")
            .participantsJson(legacy)
            .clockStateJson(objectMapper.createObjectNode())
            .build();

        assertTrue(MatchParticipantsHelper.normalizeMatch(match, objectMapper));
        assertEquals("Alice Kim", match.getParticipantsJson().path("red").path("publicDisplayName").asString());
        assertEquals("BYE", match.getParticipantsJson().path("blue").path("publicDisplayName").asString());
        assertEquals("COMPLETED", match.getStatus());
    }
}
