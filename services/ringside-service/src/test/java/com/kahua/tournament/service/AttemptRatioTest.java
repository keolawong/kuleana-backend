package com.kahua.tournament.service;

import com.kahua.tournament.entity.ScoreEvent;
import com.kahua.tournament.model.EventRules;
import com.kahua.tournament.service.progression.GroupProgressionEngine;
import com.kahua.tournament.service.progression.ProgressionModels.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AttemptRatioTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EffectiveRulesResolver resolver = new EffectiveRulesResolver(objectMapper);

    private EventRules attemptRatioRules() {
        EventRules base = EventRules.defaults();
        return new EventRules(
            base.schemaVersion(),
            "ATTEMPT_RATIO",
            "GROUP",
            base.bracketConfig(),
            new EventRules.GroupConfig("INDIVIDUAL_HEAT", "DESC", 1, "BEST_ATTEMPT", List.of("MANUAL_PLAYOFF"), 0),
            "ONE_AT_A_TIME",
            new EventRules.ClockConfig("NONE", "SHARED_CLOCK", false, false, 1, "CUMULATIVE", 1, false, 0, 0, false, null, 2, "NONE", 0,
                new EventRules.InjuryTimeoutConfig(false, 120, 1, false, "NONE")),
            base.judgingConfig(),
            base.scoringRules(),
            List.of(),
            List.of(),
            List.of(),
            base.hotkeyConfig(),
            base.audioConfig(),
            base.scoreboardConfig(),
            EventRules.AttemptRatioConfig.defaults()
        );
    }

    private ScoreEvent event(long seq, String type, JsonNode payload) {
        return ScoreEvent.builder()
            .id(UUID.randomUUID())
            .seqNo(seq)
            .eventType(type)
            .payloadJson(payload)
            .build();
    }

    @Test
    void standings_ranks6of8Above5of5Above5of6() {
        UUID p68 = UUID.randomUUID();
        UUID p55 = UUID.randomUUID();
        UUID p56 = UUID.randomUUID();

        List<CompetitorRef> comps = List.of(
            new CompetitorRef(p56, "Alice FiveSix", "Alice F.", "Dojo A", 1),
            new CompetitorRef(p55, "Bob FiveFive", "Bob F.", "Dojo B", 2),
            new CompetitorRef(p68, "Carol SixEight", "Carol S.", "Dojo C", 3)
        );
        List<GroupProgressionEngine.AttemptRecord> attempts = List.of(
            new GroupProgressionEngine.AttemptRecord(p56, 1, null, null, null, null, 0, "COMPLETED", 6, 5, 83.3, 0),
            new GroupProgressionEngine.AttemptRecord(p55, 1, null, null, null, null, 0, "COMPLETED", 5, 5, 100.0, 0),
            new GroupProgressionEngine.AttemptRecord(p68, 1, null, null, null, null, 0, "COMPLETED", 8, 6, 75.0, 0)
        );

        List<GroupProgressionEngine.StandingRow> rows = GroupProgressionEngine.calculateAttemptRatioStandings(
            comps, attempts, GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC)
        );

        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).personId()).isEqualTo(p68);
        assertThat(rows.get(0).rank()).isEqualTo(1);
        assertThat(rows.get(0).completedCount()).isEqualTo(6);
        assertThat(rows.get(0).declaredCount()).isEqualTo(8);
        assertThat(rows.get(0).completionPct()).isEqualTo(75.0);
        assertThat(rows.get(0).needsJudgeVote()).isFalse();

        assertThat(rows.get(1).personId()).isEqualTo(p55);
        assertThat(rows.get(1).rank()).isEqualTo(2);
        assertThat(rows.get(1).completionPct()).isEqualTo(100.0);
        assertThat(rows.get(1).needsJudgeVote()).isFalse();

        assertThat(rows.get(2).personId()).isEqualTo(p56);
        assertThat(rows.get(2).rank()).isEqualTo(3);
        assertThat(rows.get(2).completionPct()).isEqualTo(83.3);
        assertThat(rows.get(2).needsJudgeVote()).isFalse();
    }

    @Test
    void standings_exactTieSetsNeedsJudgeVote_andTieBreakVoteResolves() {
        UUID pA = UUID.randomUUID();
        UUID pB = UUID.randomUUID();

        List<CompetitorRef> comps = List.of(
            new CompetitorRef(pA, "Comp A", "Comp A.", "Club 1", 1),
            new CompetitorRef(pB, "Comp B", "Comp B.", "Club 2", 2)
        );

        // Exact tie: 5/6 vs 5/6 with 0 votes -> needsJudgeVote = true
        List<GroupProgressionEngine.AttemptRecord> tied = List.of(
            new GroupProgressionEngine.AttemptRecord(pA, 1, null, null, null, null, 0, "COMPLETED", 6, 5, 83.3, 0),
            new GroupProgressionEngine.AttemptRecord(pB, 1, null, null, null, null, 0, "COMPLETED", 6, 5, 83.3, 0)
        );
        List<GroupProgressionEngine.StandingRow> tiedRows = GroupProgressionEngine.calculateAttemptRatioStandings(
            comps, tied, GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC)
        );
        assertThat(tiedRows.get(0).rank()).isEqualTo(1);
        assertThat(tiedRows.get(1).rank()).isEqualTo(1);
        assertThat(tiedRows.get(0).tied()).isTrue();
        assertThat(tiedRows.get(1).tied()).isTrue();
        assertThat(tiedRows.get(0).needsJudgeVote()).isTrue();
        assertThat(tiedRows.get(1).needsJudgeVote()).isTrue();

        // Judge vote breaks tie in favor of Comp B (3 votes vs 2 votes)
        List<GroupProgressionEngine.AttemptRecord> resolved = List.of(
            new GroupProgressionEngine.AttemptRecord(pA, 1, null, null, null, null, 0, "COMPLETED", 6, 5, 83.3, 2),
            new GroupProgressionEngine.AttemptRecord(pB, 1, null, null, null, null, 0, "COMPLETED", 6, 5, 83.3, 3)
        );
        List<GroupProgressionEngine.StandingRow> resolvedRows = GroupProgressionEngine.calculateAttemptRatioStandings(
            comps, resolved, GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC)
        );
        assertThat(resolvedRows.get(0).personId()).isEqualTo(pB);
        assertThat(resolvedRows.get(0).rank()).isEqualTo(1);
        assertThat(resolvedRows.get(0).tieBreakVotes()).isEqualTo(3);
        assertThat(resolvedRows.get(0).needsJudgeVote()).isFalse();
        assertThat(resolvedRows.get(1).personId()).isEqualTo(pA);
        assertThat(resolvedRows.get(1).rank()).isEqualTo(2);
        assertThat(resolvedRows.get(1).tieBreakVotes()).isEqualTo(2);
        assertThat(resolvedRows.get(1).needsJudgeVote()).isFalse();
    }

    @Test
    void reducer_handlesAttemptDeclaredCompletedVote_andCleanUndo() {
        EventRules rules = attemptRatioRules();
        UUID compId = UUID.randomUUID();
        ObjectNode baseParticipants = objectMapper.createObjectNode();
        ObjectNode active = objectMapper.createObjectNode();
        active.put("personId", compId.toString());
        baseParticipants.set("active", active);

        ScoreEvent e1 = event(1, "ATTEMPT_DECLARED", objectMapper.valueToTree(Map.of("side", "A", "declaredCount", 6)));
        ScoreEvent e2 = event(2, "ATTEMPT_COMPLETED_UPDATED", objectMapper.valueToTree(Map.of("side", "A", "delta", 5)));
        ScoreEvent e3 = event(3, "TIE_BREAK_VOTE", objectMapper.valueToTree(Map.of("competitorId", compId.toString(), "votes", 4)));

        MatchStateReducer.ReducedMatchState state = MatchStateReducer.reduce(
            rules, baseParticipants, null, "PENDING", List.of(e1, e2, e3), objectMapper
        );
        JsonNode activeNode = state.participantsJson().get("active");
        assertThat(activeNode.get("declaredCount").asInt()).isEqualTo(6);
        assertThat(activeNode.get("completedCount").asInt()).isEqualTo(5);
        assertThat(activeNode.get("completionPct").asDouble()).isEqualTo(83.3);
        assertThat(activeNode.get("tieBreakVotes").asInt()).isEqualTo(4);
        assertThat(state.participantsJson().get("tieBreakVotesByCompetitor").get(compId.toString()).asInt()).isEqualTo(4);

        // Undo TIE_BREAK_VOTE
        ScoreEvent u1 = event(4, "UNDO", objectMapper.valueToTree(Map.of("targetSeqNo", 3)));
        MatchStateReducer.ReducedMatchState afterUndoVote = MatchStateReducer.reduce(
            rules, state.participantsJson(), state.clockStateJson(), state.matchStatus(), List.of(e1, e2, e3, u1), objectMapper
        );
        assertThat(afterUndoVote.participantsJson().get("active").get("tieBreakVotes").asInt()).isEqualTo(0);
        assertThat(afterUndoVote.participantsJson().has("tieBreakVotesByCompetitor")).isFalse();

        // Undo ATTEMPT_COMPLETED_UPDATED and ATTEMPT_DECLARED
        ScoreEvent u2 = event(5, "UNDO", objectMapper.valueToTree(Map.of("targetSeqNo", 2)));
        ScoreEvent u3 = event(6, "UNDO", objectMapper.valueToTree(Map.of("targetSeqNo", 1)));
        MatchStateReducer.ReducedMatchState afterUndoAll = MatchStateReducer.reduce(
            rules, afterUndoVote.participantsJson(), afterUndoVote.clockStateJson(), afterUndoVote.matchStatus(),
            List.of(e1, e2, e3, u1, u2, u3), objectMapper
        );
        assertThat(afterUndoAll.participantsJson().get("active").get("declaredCount").asInt()).isEqualTo(0);
        assertThat(afterUndoAll.participantsJson().get("active").get("completedCount").asInt()).isEqualTo(0);
        assertThat(afterUndoAll.participantsJson().get("active").get("completionPct").asDouble()).isEqualTo(0.0);
    }

    @Test
    void effectiveRulesResolver_hydratesAttemptRatioConfigDefaults() {
        JsonNode v2 = resolver.normalizeToV2Json(
            objectMapper.valueToTree(Map.of("scoringMode", "ATTEMPT_RATIO")), null, null, null
        );
        assertThat(v2.get("attemptRatioConfig").get("itemLabel").asString()).isEqualTo("Boards");
        assertThat(v2.get("attemptRatioConfig").get("showPercentageOnBoard").asBoolean()).isTrue();
        assertThat(v2.get("attemptRatioConfig").get("judgeVoteTieBreaker").asBoolean()).isTrue();
        assertThat(v2.get("attemptRatioConfig").get("requirePreBreakDeclarations").asBoolean()).isTrue();
    }

    @Test
    void reducer_clampsCompletedCountToDeclaredCount_andZeroBrokenTiesAtZeroPercent() {
        EventRules rules = attemptRatioRules();
        UUID compId = UUID.randomUUID();
        ObjectNode baseParticipants = objectMapper.createObjectNode();
        ObjectNode active = objectMapper.createObjectNode();
        active.put("personId", compId.toString());
        baseParticipants.set("active", active);

        ScoreEvent e1 = event(1, "ATTEMPT_DECLARED", objectMapper.valueToTree(Map.of("side", "A", "declaredCount", 5)));
        ScoreEvent e2 = event(2, "ATTEMPT_COMPLETED_UPDATED", objectMapper.valueToTree(Map.of("side", "A", "completedCount", 8)));
        MatchStateReducer.ReducedMatchState state = MatchStateReducer.reduce(
            rules, baseParticipants, null, "PENDING", List.of(e1, e2), objectMapper
        );
        JsonNode activeNode = state.participantsJson().get("active");
        assertThat(activeNode.get("declaredCount").asInt()).isEqualTo(5);
        assertThat(activeNode.get("completedCount").asInt()).isEqualTo(5);
        assertThat(activeNode.get("completionPct").asDouble()).isEqualTo(100.0);

        // 0/6 vs 0/8 both tie at 0 broken, 0.0% -> needsJudgeVote = true
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        List<CompetitorRef> comps = List.of(
            new CompetitorRef(p1, "Zero Six", "Zero S.", "Club A", 1),
            new CompetitorRef(p2, "Zero Eight", "Zero E.", "Club B", 2)
        );
        List<GroupProgressionEngine.AttemptRecord> zeroAttempts = List.of(
            new GroupProgressionEngine.AttemptRecord(p1, 1, null, null, null, null, 0, "COMPLETED", 6, 0, 0.0, 0),
            new GroupProgressionEngine.AttemptRecord(p2, 1, null, null, null, null, 0, "COMPLETED", 8, 0, 0.0, 0)
        );
        List<GroupProgressionEngine.StandingRow> zeroRows = GroupProgressionEngine.calculateAttemptRatioStandings(
            comps, zeroAttempts, GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC)
        );
        assertThat(zeroRows.get(0).completionPct()).isEqualTo(0.0);
        assertThat(zeroRows.get(1).completionPct()).isEqualTo(0.0);
        assertThat(zeroRows.get(0).needsJudgeVote()).isTrue();
        assertThat(zeroRows.get(1).needsJudgeVote()).isTrue();
    }
}
