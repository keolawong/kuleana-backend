package com.kahua.tournament.service;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class ScoreMutationServiceTest {

    @Autowired private ScoreMutationService scoreMutationService;
    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private EventConfigRepository eventConfigRepository;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private ObjectMapper objectMapper;

    private record Fixture(UUID orgId, Tournament tournament, DivisionRun divisionRun, MatchOrHeat match) {}

    private Fixture createFixture(JsonNode lockedRules) {
        UUID orgId = UUID.randomUUID();
        Tournament t = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name("Spring Open")
            .settingsJson(objectMapper.createObjectNode())
            .build());
        EventConfig cfg = eventConfigRepository.save(EventConfig.builder()
            .orgId(orgId)
            .code("EVT_" + UUID.randomUUID().toString().substring(0, 8))
            .name("Test Event")
            .scoringEngineType("SINGLE_ELIMINATION")
            .scoreboardTemplate("ADAPTIVE_V2")
            .rulesJson(lockedRules != null ? lockedRules : objectMapper.createObjectNode())
            .build());
        DivisionRun div = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId)
            .tournamentId(t.getId())
            .eventConfigId(cfg.getId())
            .name("Division 1")
            .lockedRulesJson(lockedRules)
            .build());
        MatchOrHeat match = matchOrHeatRepository.save(MatchOrHeat.builder()
            .orgId(orgId)
            .divisionRunId(div.getId())
            .status("STAGED")
            .participantsJson(objectMapper.valueToTree(Map.of(
                "red", Map.of("publicDisplayName", "Alex K.", "score", 0),
                "blue", Map.of("publicDisplayName", "Jordan M.", "score", 0)
            )))
            .clockStateJson(objectMapper.createObjectNode())
            .build());
        return new Fixture(orgId, t, div, match);
    }

    @Test
    void idempotentBatchAndOptimisticLockingWorkCorrectly() {
        Fixture f = createFixture(null);

        UUID key1 = UUID.randomUUID();
        var cmd1 = new ScoreEventCommand(
            key1, null, f.match().getId(), "SCORE_AWARDED",
            objectMapper.valueToTree(Map.of("side", "red", "delta", 2)),
            null, 0L
        );

        BatchScoreEventResponse res1 = scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(cmd1)));
        assertThat(res1.results()).hasSize(1);
        assertThat(res1.results().getFirst().deduplicated()).isFalse();
        assertThat(res1.results().getFirst().newStateVersion()).isEqualTo(1L);

        // Retry with same idempotencyKey -> deduplicated
        BatchScoreEventResponse resRetry = scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(cmd1)));
        assertThat(resRetry.results().getFirst().deduplicated()).isTrue();
        assertThat(resRetry.results().getFirst().seqNo()).isEqualTo(res1.results().getFirst().seqNo());

        // Stale state version -> StateConflictException
        var staleCmd = new ScoreEventCommand(
            UUID.randomUUID(), null, f.match().getId(), "SCORE_AWARDED",
            objectMapper.valueToTree(Map.of("side", "blue", "delta", 1)),
            null, 0L
        );
        assertThatThrownBy(() -> scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(staleCmd))))
            .isInstanceOf(ScoreMutationService.StateConflictException.class);
    }

    @Test
    void penaltyConversionsNoDoubleCountingAndCascadedUndoWorkDeterministically() {
        // Default v2 rules: 2 x pen_half (0.5) -> 1 x pen_full (1.0, AWARD_OPPONENT_POINTS +1.0, maxCount 5)
        // and 2 x pen_yellow -> 1 x pen_red (DISQUALIFY, maxCount 1)
        Fixture f = createFixture(null);

        // 1st half-point penalty on red -> penaltyPoints = 0.5, blue score = 0
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "PENALTY_APPLIED",
                objectMapper.valueToTree(Map.of("side", "red", "actionId", "pen_half")), null, null)
        )));
        MatchOrHeat after1 = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(after1.getParticipantsJson().get("red").get("penaltyPoints").asDouble()).isEqualTo(0.5);
        assertThat(after1.getParticipantsJson().get("blue").get("score").asDouble()).isEqualTo(0.0);

        // 2nd half-point penalty on red -> converts to 1 x pen_full -> blue gets +1, penaltyPoints = 1.0 (NOT 2.0!)
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "PENALTY_APPLIED",
                objectMapper.valueToTree(Map.of("side", "red", "actionId", "pen_half")), null, null)
        )));
        MatchOrHeat after2 = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(after2.getParticipantsJson().get("red").get("penaltyPoints").asDouble()).isEqualTo(1.0);
        assertThat(after2.getParticipantsJson().get("red").get("penalties").get("pen_full").asInt()).isEqualTo(1);
        assertThat(after2.getParticipantsJson().get("red").get("penalties").get("pen_half").asInt()).isEqualTo(0);
        assertThat(after2.getParticipantsJson().get("blue").get("score").asDouble()).isEqualTo(1.0);

        // Cascaded UNDO reverses 2nd half-point AND the converted full-point + opponent +1!
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "UNDO",
                objectMapper.createObjectNode(), null, null)
        )));
        MatchOrHeat afterUndo = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(afterUndo.getParticipantsJson().get("red").get("penaltyPoints").asDouble()).isEqualTo(0.5);
        assertThat(afterUndo.getParticipantsJson().get("blue").get("score").asDouble()).isEqualTo(0.0);
        assertThat(afterUndo.getParticipantsJson().get("red").get("penalties").path("pen_full").asInt(0)).isEqualTo(0);

        // 2 Yellow Cards -> 1 Red Card -> DQ triggered!
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "PENALTY_APPLIED",
                objectMapper.valueToTree(Map.of("side", "blue", "actionId", "pen_yellow")), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "PENALTY_APPLIED",
                objectMapper.valueToTree(Map.of("side", "blue", "actionId", "pen_yellow")), null, null)
        )));
        MatchOrHeat afterCards = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(afterCards.getParticipantsJson().get("blue").get("dqTriggered").asBoolean()).isTrue();
        assertThat(afterCards.getParticipantsJson().has("dqPrompt")).isTrue();
    }

    @Test
    void bestOfRoundsAndPointGapWithMinFullRoundsWorkCorrectly() {
        JsonNode bestOf3Rules = objectMapper.valueToTree(Map.of(
            "schemaVersion", 2,
            "scoringMode", "POINTS",
            "matchupCadence", "HEAD_TO_HEAD",
            "clockConfig", Map.of(
                "rounds", 3,
                "roundScoringMode", "BEST_OF_ROUNDS",
                "roundsToWin", 2,
                "roundDurationSec", 90,
                "resetPenaltiesEachRound", true
            ),
            "scoringRules", Map.of(
                "pointGapRule", Map.of("enabled", true, "gapPoints", 12, "triggerTiming", "AFTER_MIN_ROUND", "minFullRounds", 1)
            )
        ));
        Fixture f = createFixture(bestOf3Rules);

        // Round 1: Red scores 14 (hits 12-pt gap during Round 1 -> pending end of Round 1 because minFullRounds = 1)
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "SCORE_AWARDED",
                objectMapper.valueToTree(Map.of("side", "red", "delta", 14)), null, null)
        )));
        MatchOrHeat r1Mid = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(r1Mid.getParticipantsJson().get("pointGapPendingEndOfRound").asBoolean()).isTrue();
        assertThat(r1Mid.getStatus()).isEqualTo("LIVE");

        // End Round 1 -> Red credited 1 round won, Round 2 starts at 0-0
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "ROUND_ENDED",
                objectMapper.createObjectNode(), null, null)
        )));
        MatchOrHeat r2Start = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(r2Start.getParticipantsJson().get("red").get("roundsWon").asInt()).isEqualTo(1);
        assertThat(r2Start.getParticipantsJson().get("red").get("score").asInt()).isEqualTo(0);
        assertThat(r2Start.getClockStateJson().get("round").asInt()).isEqualTo(2);

        // Round 2: Red wins 5-2 -> Red reaches 2 roundsWon -> match completes 2-0 without Round 3!
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "SCORE_AWARDED",
                objectMapper.valueToTree(Map.of("side", "red", "delta", 5)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "SCORE_AWARDED",
                objectMapper.valueToTree(Map.of("side", "blue", "delta", 2)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "ROUND_ENDED",
                objectMapper.createObjectNode(), null, null)
        )));
        MatchOrHeat done = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(done.getStatus()).isEqualTo("COMPLETED");
        assertThat(done.getParticipantsJson().get("winnerSide").asString()).isEqualTo("red");
        assertThat(done.getParticipantsJson().get("winReason").asString()).isEqualTo("BEST_OF_ROUNDS");
        assertThat(done.getParticipantsJson().get("red").get("roundsWon").asInt()).isEqualTo(2);
    }

    @Test
    void timeOnlyIndependentStopsManualTimeAndAddTimeMsWorkCorrectly() {
        JsonNode timeRules = objectMapper.valueToTree(Map.of(
            "schemaVersion", 2,
            "scoringMode", "TIME_ONLY",
            "matchupCadence", "HEAD_TO_HEAD",
            "clockConfig", Map.of(
                "direction", "COUNTUP",
                "timingMode", "SHARED_START_INDEPENDENT_STOP",
                "allowManualTimeEntry", true
            ),
            "groupConfig", Map.of("rankOrder", "ASC"),
            "penaltyActions", List.of(
                Map.of("id", "pen_gate", "label", "Missed Gate", "effectType", "ADD_TIME_MS", "value", 2000, "penaltyWeight", 1.0, "color", "amber-deep", "requiresConfirmation", false)
            )
        ));
        Fixture f = createFixture(timeRules);

        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "TIMER_START",
                objectMapper.createObjectNode(), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "LANE_STOP",
                objectMapper.valueToTree(Map.of("side", "red", "elapsedMs", 18400)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "PENALTY_APPLIED",
                objectMapper.valueToTree(Map.of("side", "red", "actionId", "pen_gate")), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "MANUAL_TIME_ENTERED",
                objectMapper.valueToTree(Map.of("side", "blue", "rawElapsedMs", 19100)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "MATCH_FINALIZED",
                objectMapper.createObjectNode(), null, null)
        )));

        MatchOrHeat finished = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        // Red: 18400 + 2000 = 20400ms; Blue: 19100ms -> Blue wins ASC!
        assertThat(finished.getParticipantsJson().get("red").get("adjustedTimeMs").asLong()).isEqualTo(20400L);
        assertThat(finished.getParticipantsJson().get("blue").get("adjustedTimeMs").asLong()).isEqualTo(19100L);
        assertThat(finished.getParticipantsJson().get("winnerSide").asString()).isEqualTo("blue");
    }

    @Test
    void injuryTimeoutClockAdjustedPanelJudgedAndJudgeDecisionWorkCorrectly() {
        Fixture f = createFixture(null);

        // Start clock, trigger injury timeout (must auto-pause main clock), adjust clock, medical forfeit
        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "TIMER_START",
                objectMapper.createObjectNode(), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "INJURY_TIMEOUT_START",
                objectMapper.valueToTree(Map.of("side", "red", "durationSec", 120)), null, null)
        )));
        MatchOrHeat duringInjury = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(duringInjury.getClockStateJson().get("running").asBoolean()).isFalse();
        assertThat(duringInjury.getClockStateJson().get("injuryTimeout").get("active").asBoolean()).isTrue();
        assertThat(duringInjury.getClockStateJson().get("injuryTimeout").get("side").asString()).isEqualTo("red");
        assertThat(duringInjury.getParticipantsJson().get("red").get("injuryTimeoutsUsed").asInt()).isEqualTo(1);

        scoreMutationService.processBatch(f.orgId(), f.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "INJURY_TIMEOUT_END",
                objectMapper.valueToTree(Map.of("resumeClock", false)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "CLOCK_ADJUSTED",
                objectMapper.valueToTree(Map.of("remainingMs", 45000)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, f.match().getId(), "MEDICAL_FORFEIT",
                objectMapper.valueToTree(Map.of("side", "red")), null, null)
        )));
        MatchOrHeat forfeited = matchOrHeatRepository.findById(f.match().getId()).orElseThrow();
        assertThat(forfeited.getClockStateJson().get("remainingMs").asLong()).isEqualTo(45000L);
        assertThat(forfeited.getStatus()).isEqualTo("COMPLETED");
        assertThat(forfeited.getParticipantsJson().get("winnerSide").asString()).isEqualTo("blue");
        assertThat(forfeited.getParticipantsJson().get("winReason").asString()).isEqualTo("MEDICAL_FORFEIT");

        // PANEL_JUDGED with dropHighLow = true (5 judges: 8.0, 9.0, 9.2, 9.5, 9.8 -> drops 8.0 & 9.8 -> sum = 27.7)
        JsonNode panelRules = objectMapper.valueToTree(Map.of(
            "schemaVersion", 2,
            "scoringMode", "PANEL_JUDGED",
            "matchupCadence", "ONE_AT_A_TIME",
            "judgingConfig", Map.of("judgeCount", 5, "dropHighLow", true, "minScore", 0.0, "maxScore", 10.0)
        ));
        Fixture fp = createFixture(panelRules);
        scoreMutationService.processBatch(fp.orgId(), fp.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, fp.match().getId(), "JUDGE_SCORE_SUBMITTED",
                objectMapper.valueToTree(Map.of("side", "active", "judgeSeat", "J1", "score", 8.0)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fp.match().getId(), "JUDGE_SCORE_SUBMITTED",
                objectMapper.valueToTree(Map.of("side", "active", "judgeSeat", "J2", "score", 9.0)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fp.match().getId(), "JUDGE_SCORE_SUBMITTED",
                objectMapper.valueToTree(Map.of("side", "active", "judgeSeat", "J3", "score", 9.2)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fp.match().getId(), "JUDGE_SCORE_SUBMITTED",
                objectMapper.valueToTree(Map.of("side", "active", "judgeSeat", "J4", "score", 9.5)), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fp.match().getId(), "JUDGE_SCORE_SUBMITTED",
                objectMapper.valueToTree(Map.of("side", "active", "judgeSeat", "J5", "score", 9.8)), null, null)
        )));
        MatchOrHeat judged = matchOrHeatRepository.findById(fp.match().getId()).orElseThrow();
        assertThat(judged.getParticipantsJson().get("active").get("score").asDouble()).isEqualTo(27.7);

        // JUDGE_DECISION majority (3 of 5)
        JsonNode decisionRules = objectMapper.valueToTree(Map.of(
            "schemaVersion", 2,
            "scoringMode", "JUDGE_DECISION",
            "matchupCadence", "HEAD_TO_HEAD",
            "judgingConfig", Map.of("judgeCount", 5, "decisionType", "FLAGS")
        ));
        Fixture fd = createFixture(decisionRules);
        scoreMutationService.processBatch(fd.orgId(), fd.tournament().getId(), null, new BatchScoreEventRequest(List.of(
            new ScoreEventCommand(UUID.randomUUID(), null, fd.match().getId(), "JUDGE_DECISION_CAST",
                objectMapper.valueToTree(Map.of("judgeSeat", "J1", "voteSide", "red")), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fd.match().getId(), "JUDGE_DECISION_CAST",
                objectMapper.valueToTree(Map.of("judgeSeat", "J2", "voteSide", "blue")), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fd.match().getId(), "JUDGE_DECISION_CAST",
                objectMapper.valueToTree(Map.of("judgeSeat", "J3", "voteSide", "red")), null, null),
            new ScoreEventCommand(UUID.randomUUID(), null, fd.match().getId(), "JUDGE_DECISION_CAST",
                objectMapper.valueToTree(Map.of("judgeSeat", "J4", "voteSide", "red")), null, null)
        )));
        MatchOrHeat decided = matchOrHeatRepository.findById(fd.match().getId()).orElseThrow();
        assertThat(decided.getParticipantsJson().get("red").get("judgeFlags").asInt()).isEqualTo(3);
        assertThat(decided.getParticipantsJson().get("winnerSide").asString()).isEqualTo("red");
        assertThat(decided.getParticipantsJson().get("winReason").asString()).isEqualTo("JUDGE_DECISION");
    }
}
