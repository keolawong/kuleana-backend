package com.kahua.tournament.service;

import com.kahua.tournament.entity.ScoreEvent;
import com.kahua.tournament.model.EventRules;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Pure, deterministic state reducer over the append-only ScoreEvent ledger for a MatchOrHeat.
 * Guarantees identical state across live operator taps, cascaded UNDOs, and offline /events/batch replays.
 */
public final class MatchStateReducer {

    private MatchStateReducer() {}

    public record ReducedMatchState(
        ObjectNode participantsJson,
        ObjectNode clockStateJson,
        String matchStatus,
        String winnerSide,
        String winReason
    ) {}

    private static final Set<String> UNDOABLE_EVENT_TYPES = Set.of(
        "SCORE_AWARDED",
        "DIRECT_SCORE_ENTERED",
        "PENALTY",
        "PENALTY_APPLIED",
        "MANUAL_TIME_ENTERED",
        "LANE_STOP",
        "STOPWATCH_STOP",
        "JUDGE_SCORE_SUBMITTED",
        "JUDGE_DECISION_CAST",
        "COMPETITOR_STATUS_SET",
        "ATTEMPT_DECLARED",
        "ATTEMPT_COMPLETED_UPDATED",
        "TIE_BREAK_VOTE"
    );

    private static class SideState {
        double rawPoints = 0.0;
        double pointDeductions = 0.0;
        double opponentAwardedPoints = 0.0;
        boolean hasDirectScore = false;
        double directScore = 0.0;

        int roundsWon = 0;
        final List<Double> roundScores = new ArrayList<>();

        // Penalty counts received directly in the current scope (reset per round if resetPenaltiesEachRound)
        final Map<String, Integer> directPenaltyCounts = new LinkedHashMap<>();
        // Post-conversion effective counts (unconverted remainder + converted targets)
        final Map<String, Integer> effectivePenaltyCounts = new LinkedHashMap<>();
        int totalRawPenalties = 0;
        double penaltyPoints = 0.0;

        Long rawElapsedMs = null;
        long timePenaltyMs = 0L;
        int attemptNumber = 1;
        final List<ObjectNode> attempts = new ArrayList<>();

        final Map<String, Double> judgeScores = new LinkedHashMap<>();
        int judgeFlags = 0;

        int declaredCount = 0;
        int completedCount = 0;
        boolean hasAttemptRatioData = false;
        int tieBreakVotes = 0;

        int injuryTimeoutsUsed = 0;
        boolean dqTriggered = false;
        String dqReason = null;
        String status = "ACTIVE";

        void resetForNewRound(boolean resetPenalties) {
            rawPoints = 0.0;
            pointDeductions = 0.0;
            opponentAwardedPoints = 0.0;
            hasDirectScore = false;
            directScore = 0.0;
            if (resetPenalties) {
                directPenaltyCounts.clear();
                effectivePenaltyCounts.clear();
                totalRawPenalties = 0;
                penaltyPoints = 0.0;
                timePenaltyMs = 0L;
            }
        }
    }

    /**
     * Pure deterministic reduction of a match's ScoreEvent ledger against EventRules.
     */
    public static ReducedMatchState reduce(
        EventRules rules,
        JsonNode baseParticipantsJson,
        JsonNode baseClockStateJson,
        String initialStatus,
        List<ScoreEvent> events,
        ObjectMapper objectMapper
    ) {
        EventRules effectiveRules = rules != null ? rules : EventRules.defaults();
        EventRules.ClockConfig clockCfg = effectiveRules.clockConfig() != null
            ? effectiveRules.clockConfig() : EventRules.ClockConfig.defaults();
        EventRules.ScoringRules scoringCfg = effectiveRules.scoringRules() != null
            ? effectiveRules.scoringRules() : EventRules.ScoringRules.defaults();
        EventRules.JudgingConfig judgingCfg = effectiveRules.judgingConfig() != null
            ? effectiveRules.judgingConfig() : EventRules.JudgingConfig.defaults();

        Map<String, EventRules.PointAction> pointActionMap = new LinkedHashMap<>();
        if (effectiveRules.pointActions() != null) {
            for (EventRules.PointAction pa : effectiveRules.pointActions()) {
                if (pa.id() != null) pointActionMap.put(pa.id(), pa);
            }
        }
        Map<String, EventRules.PenaltyAction> penaltyActionMap = new LinkedHashMap<>();
        if (effectiveRules.penaltyActions() != null) {
            for (EventRules.PenaltyAction pa : effectiveRules.penaltyActions()) {
                if (pa.id() != null) penaltyActionMap.put(pa.id(), pa);
            }
        }
        List<EventRules.PenaltyConversion> conversions = effectiveRules.penaltyConversions() != null
            ? effectiveRules.penaltyConversions() : List.of();

        // Pass 1: Resolve active events after applying UNDOs (cascaded undo removes trigger events before replay)
        List<ScoreEvent> orderedEvents = events != null ? events : List.of();
        Set<Integer> undoneIndices = new HashSet<>();
        Deque<Integer> undoStack = new ArrayDeque<>();

        for (int i = 0; i < orderedEvents.size(); i++) {
            ScoreEvent ev = orderedEvents.get(i);
            String type = ev.getEventType() != null ? ev.getEventType().toUpperCase(Locale.ROOT) : "";
            if ("UNDO".equals(type)) {
                JsonNode payload = ev.getPayloadJson();
                boolean targeted = false;
                if (payload != null && payload.hasNonNull("targetEventId")) {
                    String targetId = payload.get("targetEventId").asString("");
                    for (int j = i - 1; j >= 0; j--) {
                        if (!undoneIndices.contains(j) && orderedEvents.get(j).getId() != null
                            && orderedEvents.get(j).getId().toString().equals(targetId)) {
                            undoneIndices.add(j);
                            undoStack.remove(j);
                            targeted = true;
                            break;
                        }
                    }
                } else if (payload != null && payload.hasNonNull("targetSeqNo")) {
                    long targetSeq = payload.get("targetSeqNo").asLong(-1);
                    for (int j = i - 1; j >= 0; j--) {
                        if (!undoneIndices.contains(j) && orderedEvents.get(j).getSeqNo() == targetSeq) {
                            undoneIndices.add(j);
                            undoStack.remove(j);
                            targeted = true;
                            break;
                        }
                    }
                }
                if (!targeted && !undoStack.isEmpty()) {
                    undoneIndices.add(undoStack.pop());
                }
            } else if (UNDOABLE_EVENT_TYPES.contains(type)) {
                undoStack.push(i);
            }
        }

        // Initialize participants & clock state
        ObjectNode participants = baseParticipantsJson != null && baseParticipantsJson.isObject()
            ? (ObjectNode) baseParticipantsJson.deepCopy()
            : objectMapper.createObjectNode();

        ObjectNode clock = baseClockStateJson != null && baseClockStateJson.isObject() && !baseClockStateJson.isEmpty()
            ? (ObjectNode) baseClockStateJson.deepCopy()
            : new EffectiveRulesResolver(objectMapper).buildInitialClockStateJson(effectiveRules);

        Map<String, SideState> sides = new LinkedHashMap<>();
        sides.put("red", new SideState());
        sides.put("blue", new SideState());
        if (participants.has("active") || "ONE_AT_A_TIME".equalsIgnoreCase(effectiveRules.matchupCadence())) {
            sides.put("active", new SideState());
        }

        Map<String, String> judgeVotes = new LinkedHashMap<>();
        Map<String, Integer> tieBreakVotesByCompetitor = new LinkedHashMap<>();
        String matchStatus = initialStatus != null ? initialStatus : "PENDING";
        String winnerSide = null;
        String winReason = null;
        boolean pointGapTriggered = false;
        boolean pointGapPendingEndOfRound = false;
        int currentRound = clock.path("round").asInt(1);

        // Pass 2: Deterministic replay of all non-undone events
        for (int i = 0; i < orderedEvents.size(); i++) {
            if (undoneIndices.contains(i)) {
                continue;
            }
            ScoreEvent ev = orderedEvents.get(i);
            String type = ev.getEventType() != null ? ev.getEventType().toUpperCase(Locale.ROOT) : "";
            JsonNode payload = ev.getPayloadJson();
            if (payload == null) {
                payload = objectMapper.createObjectNode();
            }

            switch (type) {
                case "UNDO", "PENALTY_CONVERSION" -> {
                    // Already handled by Pass 1 / derived during replay
                }
                case "TIMER_START" -> {
                    if (payload.isObject() && payload.has("remainingMs")) {
                        mergeClockFields(clock, payload);
                    }
                    clock.put("running", true);
                    if ("SHARED_START_INDEPENDENT_STOP".equalsIgnoreCase(clockCfg.timingMode())) {
                        ObjectNode lanes = ensureLanes(clock, objectMapper);
                        for (String laneKey : List.of("red", "blue")) {
                            ObjectNode lane = (ObjectNode) lanes.get(laneKey);
                            if (!lane.path("stopped").asBoolean(false)) {
                                lane.put("running", true);
                            }
                        }
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "TIMER_PAUSE", "CLOCK_SYNC" -> {
                    if (payload.isObject()) {
                        mergeClockFields(clock, payload);
                    }
                    if ("TIMER_PAUSE".equals(type)) {
                        clock.put("running", false);
                    }
                    if (clock.has("round")) {
                        currentRound = clock.get("round").asInt(currentRound);
                    }
                }
                case "CLOCK_ADJUSTED" -> {
                    if (payload.hasNonNull("remainingMs")) {
                        clock.put("remainingMs", Math.max(0L, payload.get("remainingMs").asLong()));
                    } else if (payload.hasNonNull("deltaMs")) {
                        long cur = clock.path("remainingMs").asLong(0L);
                        clock.put("remainingMs", Math.max(0L, cur + payload.get("deltaMs").asLong()));
                    }
                    if (payload.hasNonNull("elapsedMs")) {
                        clock.put("elapsedMs", Math.max(0L, payload.get("elapsedMs").asLong()));
                    }
                    if (payload.hasNonNull("round")) {
                        currentRound = Math.max(1, payload.get("round").asInt(currentRound));
                        clock.put("round", currentRound);
                    }
                    if (payload.hasNonNull("phase")) {
                        clock.put("phase", payload.get("phase").asString("REGULATION"));
                    }
                }
                case "INJURY_TIMEOUT_START" -> {
                    String side = normalizeSide(payload.path("side").asString("red"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    st.injuryTimeoutsUsed++;

                    EventRules.InjuryTimeoutConfig itCfg = clockCfg.injuryTimeout() != null
                        ? clockCfg.injuryTimeout() : EventRules.InjuryTimeoutConfig.defaults();
                    int durationSec = payload.hasNonNull("durationSec")
                        ? payload.get("durationSec").asInt(itCfg.durationSec())
                        : itCfg.durationSec();
                    long durationMs = Math.max(0L, durationSec * 1000L);

                    ObjectNode injuryNode = ensureInjuryNode(clock, objectMapper, itCfg);
                    injuryNode.put("active", true);
                    injuryNode.put("side", side);
                    injuryNode.put("durationMs", durationMs);
                    injuryNode.put("remainingMs", payload.hasNonNull("remainingMs") ? payload.get("remainingMs").asLong(durationMs) : durationMs);
                    injuryNode.put("medicalForfeitPrompt", false);

                    if (itCfg.pauseMatchClock()) {
                        clock.put("running", false);
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "INJURY_TIMEOUT_END" -> {
                    EventRules.InjuryTimeoutConfig itCfg = clockCfg.injuryTimeout() != null
                        ? clockCfg.injuryTimeout() : EventRules.InjuryTimeoutConfig.defaults();
                    ObjectNode injuryNode = ensureInjuryNode(clock, objectMapper, itCfg);
                    injuryNode.put("active", false);
                    injuryNode.putNull("side");
                    injuryNode.put("remainingMs", Math.max(0L, itCfg.durationSec() * 1000L));
                    injuryNode.put("medicalForfeitPrompt", false);
                    if (payload.path("resumeClock").asBoolean(false)) {
                        clock.put("running", true);
                    }
                }
                case "MEDICAL_FORFEIT" -> {
                    String side = normalizeSide(payload.path("side").asString("red"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    st.status = "MEDICAL_FORFEIT";
                    EventRules.InjuryTimeoutConfig itCfg = clockCfg.injuryTimeout() != null
                        ? clockCfg.injuryTimeout() : EventRules.InjuryTimeoutConfig.defaults();
                    ObjectNode injuryNode = ensureInjuryNode(clock, objectMapper, itCfg);
                    injuryNode.put("active", false);
                    clock.put("running", false);
                    if ("HEAD_TO_HEAD".equalsIgnoreCase(effectiveRules.matchupCadence())) {
                        winnerSide = oppositeSide(side);
                        winReason = "MEDICAL_FORFEIT";
                        matchStatus = "COMPLETED";
                    }
                }
                case "SCORE_AWARDED" -> {
                    String side = normalizeSide(payload.path("side").asString("red"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    double delta = resolvePointDelta(payload, pointActionMap);
                    st.rawPoints += delta;
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "DIRECT_SCORE_ENTERED" -> {
                    String side = normalizeSide(payload.path("side").asString("active"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    st.hasDirectScore = true;
                    st.directScore = payload.path("score").asDouble(0.0);
                    if (payload.hasNonNull("attemptNumber")) {
                        st.attemptNumber = payload.get("attemptNumber").asInt(st.attemptNumber);
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "PENALTY", "PENALTY_APPLIED" -> {
                    String side = normalizeSide(payload.path("side").asString("red"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    String actionId = payload.hasNonNull("actionId")
                        ? payload.get("actionId").asString()
                        : payload.path("penaltyId").asString(null);
                    if (actionId != null && penaltyActionMap.containsKey(actionId)) {
                        st.directPenaltyCounts.merge(actionId, 1, Integer::sum);
                        st.totalRawPenalties++;
                    } else if (payload.hasNonNull("delta")) {
                        // Legacy penalty with direct numeric delta
                        double delta = payload.get("delta").asDouble(0.0);
                        if (delta < 0) {
                            st.pointDeductions += Math.abs(delta);
                        } else {
                            st.rawPoints += delta;
                        }
                        st.totalRawPenalties++;
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "LANE_STOP", "STOPWATCH_STOP" -> {
                    String side = normalizeSide(payload.path("side").asString("active"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    long elapsedMs = Math.max(0L, payload.path("elapsedMs").asLong(0L));
                    st.rawElapsedMs = elapsedMs;
                    if ("SHARED_START_INDEPENDENT_STOP".equalsIgnoreCase(clockCfg.timingMode())) {
                        ObjectNode lanes = ensureLanes(clock, objectMapper);
                        ObjectNode lane = lanes.has(side) && lanes.get(side).isObject()
                            ? (ObjectNode) lanes.get(side)
                            : objectMapper.createObjectNode();
                        lane.put("running", false);
                        lane.put("stopped", true);
                        lane.put("elapsedMs", elapsedMs);
                        lanes.set(side, lane);
                        boolean redStopped = lanes.path("red").path("stopped").asBoolean(false);
                        boolean blueStopped = lanes.path("blue").path("stopped").asBoolean(false);
                        if (redStopped && blueStopped) {
                            clock.put("running", false);
                        }
                    } else {
                        clock.put("running", false);
                        clock.put("elapsedMs", elapsedMs);
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "MANUAL_TIME_ENTERED" -> {
                    String side = normalizeSide(payload.path("side").asString("active"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    long rawMs = Math.max(0L, payload.path("rawElapsedMs").asLong(payload.path("elapsedMs").asLong(0L)));
                    st.rawElapsedMs = rawMs;
                    if (payload.hasNonNull("attemptNumber")) {
                        st.attemptNumber = payload.get("attemptNumber").asInt(st.attemptNumber);
                    }
                    if ("SHARED_START_INDEPENDENT_STOP".equalsIgnoreCase(clockCfg.timingMode())) {
                        ObjectNode lanes = ensureLanes(clock, objectMapper);
                        if (lanes.has(side) && lanes.get(side).isObject()) {
                            ObjectNode lane = (ObjectNode) lanes.get(side);
                            lane.put("running", false);
                            lane.put("stopped", true);
                            lane.put("elapsedMs", rawMs);
                        }
                    } else {
                        clock.put("elapsedMs", rawMs);
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "ATTEMPT_COMPLETED" -> {
                    recomputePenaltiesAndEffects(sides, penaltyActionMap, conversions, scoringCfg);
                    String side = normalizeSide(payload.path("side").asString("active"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    int attemptNo = payload.hasNonNull("attemptNumber") ? payload.get("attemptNumber").asInt() : st.attemptNumber;
                    String attemptStatus = payload.path("status").asString(st.status);
                    double adjScore = computeSideScore(st, scoringCfg, judgingCfg, effectiveRules.scoringMode());
                    Long adjTime = st.rawElapsedMs != null ? st.rawElapsedMs + st.timePenaltyMs : null;

                    ObjectNode attemptNode = objectMapper.createObjectNode();
                    attemptNode.put("attemptNumber", attemptNo);
                    attemptNode.put("status", attemptStatus);
                    attemptNode.put("rawPoints", st.hasDirectScore ? st.directScore : st.rawPoints);
                    attemptNode.put("adjustedScore", adjScore);
                    if (st.rawElapsedMs != null) attemptNode.put("rawElapsedMs", st.rawElapsedMs);
                    attemptNode.put("timePenaltyMs", st.timePenaltyMs);
                    if (adjTime != null) attemptNode.put("adjustedTimeMs", adjTime);
                    st.attempts.add(attemptNode);

                    int maxAttempts = effectiveRules.groupConfig() != null ? Math.max(1, effectiveRules.groupConfig().maxAttempts()) : 1;
                    if (attemptNo < maxAttempts) {
                        st.attemptNumber = attemptNo + 1;
                        st.rawElapsedMs = null;
                        st.resetForNewRound(true);
                    }
                }
                case "COMPETITOR_STATUS_SET" -> {
                    String side = normalizeSide(payload.path("side").asString("active"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    String status = payload.path("status").asString("ACTIVE").toUpperCase(Locale.ROOT);
                    st.status = status;
                    if ("DQ".equals(status)) {
                        st.dqTriggered = true;
                        st.dqReason = payload.path("reason").asString("DISQUALIFIED");
                    }
                }
                case "JUDGE_SCORE_SUBMITTED" -> {
                    String side = normalizeSide(payload.path("side").asString("active"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    String seat = payload.path("judgeSeat").asString("J1");
                    double rawScore = payload.path("score").asDouble(0.0);
                    double clamped = Math.max(judgingCfg.minScore(), Math.min(judgingCfg.maxScore(), rawScore));
                    st.judgeScores.put(seat, clamped);
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "JUDGE_DECISION_CAST" -> {
                    String seat = payload.path("judgeSeat").asString("J1");
                    String voteSide = payload.path("voteSide").asString("");
                    if ("red".equalsIgnoreCase(voteSide) || "blue".equalsIgnoreCase(voteSide)) {
                        judgeVotes.put(seat, voteSide.toLowerCase(Locale.ROOT));
                    }
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "ROUND_ENDED", "ROUND_COMPLETE" -> {
                    recomputePenaltiesAndEffects(sides, penaltyActionMap, conversions, scoringCfg);
                    double redScore = computeSideScore(sides.get("red"), scoringCfg, judgingCfg, effectiveRules.scoringMode());
                    double blueScore = computeSideScore(sides.get("blue"), scoringCfg, judgingCfg, effectiveRules.scoringMode());

                    // Check deferred Point Gap Rule at end of round
                    EventRules.PointGapRule pgr = scoringCfg.pointGapRule();
                    if (pgr != null && pgr.enabled() && Math.abs(redScore - blueScore) >= pgr.gapPoints()) {
                        String timing = pgr.triggerTiming() != null ? pgr.triggerTiming().toUpperCase(Locale.ROOT) : "AFTER_MIN_ROUND";
                        if ("END_OF_ROUND".equals(timing)
                            || ("AFTER_MIN_ROUND".equals(timing) && currentRound >= pgr.minFullRounds())) {
                            pointGapTriggered = true;
                            pointGapPendingEndOfRound = false;
                            if (!"BEST_OF_ROUNDS".equalsIgnoreCase(clockCfg.roundScoringMode())) {
                                winnerSide = redScore > blueScore ? "red" : "blue";
                                winReason = "POINT_GAP";
                                matchStatus = "COMPLETED";
                                clock.put("running", false);
                                clock.put("phase", "FINISHED");
                                break;
                            }
                        }
                    }

                    if ("BEST_OF_ROUNDS".equalsIgnoreCase(clockCfg.roundScoringMode())) {
                        String roundWinner = payload.hasNonNull("winnerSide")
                            ? payload.get("winnerSide").asString().toLowerCase(Locale.ROOT)
                            : (redScore > blueScore ? "red" : (blueScore > redScore ? "blue" : null));

                        sides.get("red").roundScores.add(redScore);
                        sides.get("blue").roundScores.add(blueScore);

                        if ("red".equals(roundWinner)) {
                            sides.get("red").roundsWon++;
                        } else if ("blue".equals(roundWinner)) {
                            sides.get("blue").roundsWon++;
                        }

                        int roundsToWin = Math.max(1, clockCfg.roundsToWin());
                        if (sides.get("red").roundsWon >= roundsToWin) {
                            winnerSide = "red";
                            winReason = "BEST_OF_ROUNDS";
                            matchStatus = "COMPLETED";
                            clock.put("running", false);
                            clock.put("phase", "FINISHED");
                        } else if (sides.get("blue").roundsWon >= roundsToWin) {
                            winnerSide = "blue";
                            winReason = "BEST_OF_ROUNDS";
                            matchStatus = "COMPLETED";
                            clock.put("running", false);
                            clock.put("phase", "FINISHED");
                        } else if (currentRound < clockCfg.rounds()) {
                            currentRound++;
                            clock.put("round", currentRound);
                            clock.put("remainingMs", Math.max(0L, clockCfg.roundDurationSec() * 1000L));
                            clock.put("running", false);
                            sides.get("red").resetForNewRound(clockCfg.resetPenaltiesEachRound());
                            sides.get("blue").resetForNewRound(clockCfg.resetPenaltiesEachRound());
                            pointGapTriggered = false;
                            pointGapPendingEndOfRound = false;
                        }
                    } else if (currentRound < clockCfg.rounds()) {
                        currentRound++;
                        clock.put("round", currentRound);
                        clock.put("remainingMs", Math.max(0L, clockCfg.roundDurationSec() * 1000L));
                        clock.put("running", false);
                    }
                }
                case "DQ_APPLIED" -> {
                    String side = normalizeSide(payload.path("side").asString("red"), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    st.dqTriggered = true;
                    st.dqReason = payload.path("reason").asString("DQ_APPLIED");
                    st.status = "DQ";
                    clock.put("running", false);
                    clock.put("phase", "FINISHED");
                    if ("HEAD_TO_HEAD".equalsIgnoreCase(effectiveRules.matchupCadence())) {
                        winnerSide = oppositeSide(side);
                        winReason = "DQ";
                    }
                    matchStatus = "COMPLETED";
                }
                case "ATTEMPT_DECLARED" -> {
                    String side = normalizeAttemptSide(payload.path("side").asString(null), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    int declared = Math.max(0, payload.path("declaredCount").asInt(0));
                    st.declaredCount = declared;
                    if (declared > 0 && st.completedCount > declared) {
                        st.completedCount = declared;
                    }
                    st.hasAttemptRatioData = true;
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "ATTEMPT_COMPLETED_UPDATED" -> {
                    String side = normalizeAttemptSide(payload.path("side").asString(null), effectiveRules);
                    SideState st = sides.computeIfAbsent(side, k -> new SideState());
                    int nextCompleted;
                    if (payload.hasNonNull("completedCount")) {
                        nextCompleted = Math.max(0, payload.get("completedCount").asInt(0));
                    } else if (payload.hasNonNull("delta")) {
                        nextCompleted = Math.max(0, st.completedCount + payload.get("delta").asInt(0));
                    } else {
                        nextCompleted = st.completedCount;
                    }
                    if (st.declaredCount > 0 && nextCompleted > st.declaredCount) {
                        nextCompleted = st.declaredCount;
                    }
                    st.completedCount = nextCompleted;
                    st.hasAttemptRatioData = true;
                    if ("PENDING".equals(matchStatus) || "STAGED".equals(matchStatus)) {
                        matchStatus = "LIVE";
                    }
                }
                case "TIE_BREAK_VOTE" -> {
                    if (payload.has("votesByCompetitor") && payload.get("votesByCompetitor").isObject()) {
                        for (var entry : payload.get("votesByCompetitor").properties()) {
                            int v = Math.max(0, entry.getValue().asInt(0));
                            tieBreakVotesByCompetitor.put(entry.getKey(), v);
                            applyVoteToMatchingSide(sides, participants, entry.getKey(), v);
                        }
                    } else if (payload.hasNonNull("competitorId")) {
                        String compId = payload.get("competitorId").asString("");
                        int v = Math.max(0, payload.path("votes").asInt(0));
                        if (!compId.isBlank()) {
                            tieBreakVotesByCompetitor.put(compId, v);
                            applyVoteToMatchingSide(sides, participants, compId, v);
                        }
                    }
                }
                case "MATCH_FINALIZED" -> {
                    if (payload.has("participantsSnapshot") && payload.get("participantsSnapshot").isObject()) {
                        // Preserve any metadata from snapshot (e.g. names), while still keeping reducer math authoritative
                        ObjectNode snap = (ObjectNode) payload.get("participantsSnapshot");
                        for (var entry : snap.properties()) {
                            if (!participants.has(entry.getKey())) {
                                participants.set(entry.getKey(), entry.getValue().deepCopy());
                            }
                        }
                    }
                    if (payload.hasNonNull("winnerSide")) {
                        winnerSide = payload.get("winnerSide").asString();
                    }
                    if (payload.hasNonNull("winReason")) {
                        winReason = payload.get("winReason").asString();
                    }
                    clock.put("running", false);
                    clock.put("phase", "FINISHED");
                    matchStatus = "COMPLETED";
                }
                default -> {
                    // Unrecognized or metadata-only event; preserve in ledger without mutating scores
                }
            }
        }

        // Finalize penalty conversions, opponent points, and 3 independent DQ triggers
        recomputePenaltiesAndEffects(sides, penaltyActionMap, conversions, scoringCfg);

        // Tally judge decision flags
        int redFlags = 0;
        int blueFlags = 0;
        for (String vote : judgeVotes.values()) {
            if ("red".equals(vote)) redFlags++;
            else if ("blue".equals(vote)) blueFlags++;
        }
        sides.get("red").judgeFlags = redFlags;
        sides.get("blue").judgeFlags = blueFlags;

        double redScore = computeSideScore(sides.get("red"), scoringCfg, judgingCfg, effectiveRules.scoringMode());
        double blueScore = computeSideScore(sides.get("blue"), scoringCfg, judgingCfg, effectiveRules.scoringMode());

        // Evaluate immediate Point Gap Rule if not yet finalized
        EventRules.PointGapRule pgr = scoringCfg.pointGapRule();
        if (pgr != null && pgr.enabled()
            && ("POINTS".equalsIgnoreCase(effectiveRules.scoringMode()))
            && "HEAD_TO_HEAD".equalsIgnoreCase(effectiveRules.matchupCadence())
            && Math.abs(redScore - blueScore) >= pgr.gapPoints()) {
            String timing = pgr.triggerTiming() != null ? pgr.triggerTiming().toUpperCase(Locale.ROOT) : "AFTER_MIN_ROUND";
            if ("IMMEDIATE".equals(timing) || ("AFTER_MIN_ROUND".equals(timing) && currentRound > pgr.minFullRounds())) {
                pointGapTriggered = true;
                if (winnerSide == null) {
                    winnerSide = redScore > blueScore ? "red" : "blue";
                    winReason = "POINT_GAP";
                }
            } else {
                pointGapPendingEndOfRound = true;
            }
        }

        // Evaluate Max Score Cap
        if (scoringCfg.maxScoreCap() != null && winnerSide == null
            && "POINTS".equalsIgnoreCase(effectiveRules.scoringMode())
            && "HEAD_TO_HEAD".equalsIgnoreCase(effectiveRules.matchupCadence())) {
            if (redScore >= scoringCfg.maxScoreCap() && redScore > blueScore) {
                winnerSide = "red";
                winReason = "MAX_SCORE_CAP";
            } else if (blueScore >= scoringCfg.maxScoreCap() && blueScore > redScore) {
                winnerSide = "blue";
                winReason = "MAX_SCORE_CAP";
            }
        }

        // Evaluate JUDGE_DECISION majority
        if ("JUDGE_DECISION".equalsIgnoreCase(effectiveRules.scoringMode()) && winnerSide == null) {
            int majority = (Math.max(1, judgingCfg.judgeCount()) / 2) + 1;
            if (redFlags >= majority) {
                winnerSide = "red";
                winReason = "JUDGE_DECISION";
            } else if (blueFlags >= majority) {
                winnerSide = "blue";
                winReason = "JUDGE_DECISION";
            }
        }

        // If MATCH_FINALIZED without explicit winnerSide, determine winner from mode rules
        if ("COMPLETED".equals(matchStatus) && winnerSide == null
            && "HEAD_TO_HEAD".equalsIgnoreCase(effectiveRules.matchupCadence())) {
            winnerSide = resolveWinnerFromMode(effectiveRules, sides, redScore, blueScore, participants);
            if (winReason == null && winnerSide != null) {
                winReason = effectiveRules.scoringMode();
            }
        }

        // Project reduced side states back into participantsJson
        for (Map.Entry<String, SideState> entry : sides.entrySet()) {
            String sideKey = entry.getKey();
            SideState st = entry.getValue();
            if (!participants.has(sideKey) && "active".equals(sideKey)
                && !"ONE_AT_A_TIME".equalsIgnoreCase(effectiveRules.matchupCadence())) {
                continue;
            }
            ObjectNode sideNode = participants.has(sideKey) && participants.get(sideKey).isObject()
                ? (ObjectNode) participants.get(sideKey)
                : objectMapper.createObjectNode();

            double finalScore = computeSideScore(st, scoringCfg, judgingCfg, effectiveRules.scoringMode());
            putCleanNumber(sideNode, "score", finalScore);
            putCleanNumber(sideNode, "rawPoints", st.hasDirectScore ? st.directScore : st.rawPoints);
            putCleanNumber(sideNode, "pointDeductions", st.pointDeductions);
            sideNode.put("roundsWon", st.roundsWon);
            ArrayNode roundScoresArr = objectMapper.createArrayNode();
            for (Double rs : st.roundScores) roundScoresArr.add(rs);
            sideNode.set("roundScores", roundScoresArr);

            ObjectNode penaltiesObj = objectMapper.createObjectNode();
            for (var pe : st.effectivePenaltyCounts.entrySet()) {
                penaltiesObj.put(pe.getKey(), pe.getValue());
            }
            sideNode.set("penalties", penaltiesObj);
            ObjectNode rawPenaltiesObj = objectMapper.createObjectNode();
            for (var pe : st.directPenaltyCounts.entrySet()) {
                rawPenaltiesObj.put(pe.getKey(), pe.getValue());
            }
            sideNode.set("rawPenalties", rawPenaltiesObj);
            sideNode.put("totalPenalties", st.totalRawPenalties);
            sideNode.put("warnings", st.totalRawPenalties);
            putCleanNumber(sideNode, "penaltyPoints", st.penaltyPoints);

            sideNode.put("dqTriggered", st.dqTriggered);
            if (st.dqReason != null) sideNode.put("dqReason", st.dqReason);
            else sideNode.putNull("dqReason");
            sideNode.put("status", st.status);
            sideNode.put("injuryTimeoutsUsed", st.injuryTimeoutsUsed);

            // Time-only fields
            if (st.rawElapsedMs != null) {
                sideNode.put("rawElapsedMs", st.rawElapsedMs);
                sideNode.put("adjustedTimeMs", st.rawElapsedMs + st.timePenaltyMs);
            } else {
                sideNode.remove("rawElapsedMs");
                sideNode.remove("adjustedTimeMs");
            }
            sideNode.put("timePenaltyMs", st.timePenaltyMs);
            sideNode.put("attemptNumber", st.attemptNumber);
            if (!st.attempts.isEmpty()) {
                ArrayNode attemptsArr = objectMapper.createArrayNode();
                for (ObjectNode a : st.attempts) attemptsArr.add(a);
                sideNode.set("attempts", attemptsArr);
            } else {
                sideNode.remove("attempts");
            }

            // Panel-judged & Judge-decision fields
            if (!st.judgeScores.isEmpty()) {
                ObjectNode jsNode = objectMapper.createObjectNode();
                for (var je : st.judgeScores.entrySet()) {
                    jsNode.put(je.getKey(), je.getValue());
                }
                sideNode.set("judgeScores", jsNode);
            } else {
                sideNode.remove("judgeScores");
            }
            sideNode.put("judgeFlags", st.judgeFlags);

            // ATTEMPT_RATIO fields
            if ("ATTEMPT_RATIO".equalsIgnoreCase(effectiveRules.scoringMode()) || st.hasAttemptRatioData) {
                sideNode.put("declaredCount", st.declaredCount);
                sideNode.put("completedCount", st.completedCount);
                sideNode.put("completionPct", computeCompletionPct(st.completedCount, st.declaredCount));
            } else {
                sideNode.remove("declaredCount");
                sideNode.remove("completedCount");
                sideNode.remove("completionPct");
            }
            sideNode.put("tieBreakVotes", st.tieBreakVotes);

            participants.set(sideKey, sideNode);
        }

        if (!tieBreakVotesByCompetitor.isEmpty()) {
            ObjectNode votesNode = objectMapper.createObjectNode();
            for (var ve : tieBreakVotesByCompetitor.entrySet()) {
                votesNode.put(ve.getKey(), ve.getValue());
            }
            participants.set("tieBreakVotesByCompetitor", votesNode);
        } else {
            participants.remove("tieBreakVotesByCompetitor");
        }

        // Attach match-level flags
        if (winnerSide != null) {
            participants.put("winnerSide", winnerSide);
        }
        if (winReason != null) {
            participants.put("winReason", winReason);
        }
        participants.put("pointGapTriggered", pointGapTriggered);
        participants.put("pointGapPendingEndOfRound", pointGapPendingEndOfRound);

        // Surface DQ prompt if any side hit a DQ threshold
        ObjectNode dqPrompt = null;
        for (Map.Entry<String, SideState> entry : sides.entrySet()) {
            if (entry.getValue().dqTriggered) {
                dqPrompt = objectMapper.createObjectNode();
                dqPrompt.put("side", entry.getKey());
                dqPrompt.put("reason", entry.getValue().dqReason != null ? entry.getValue().dqReason : "DQ_THRESHOLD_REACHED");
                break;
            }
        }
        if (dqPrompt != null) {
            participants.set("dqPrompt", dqPrompt);
        } else {
            participants.remove("dqPrompt");
        }

        return new ReducedMatchState(participants, clock, matchStatus, winnerSide, winReason);
    }

    /**
     * Recomputes penalty conversions (N of A -> M of B with zero double-counting),
     * penalty effects (DEDUCT_POINTS, AWARD_OPPONENT_POINTS, ADD_TIME_MS, DISQUALIFY),
     * and all 3 independent DQ trigger conditions.
     */
    private static void recomputePenaltiesAndEffects(
        Map<String, SideState> sides,
        Map<String, EventRules.PenaltyAction> penaltyActionMap,
        List<EventRules.PenaltyConversion> conversions,
        EventRules.ScoringRules scoringCfg
    ) {
        // Clear derived penalty fields before recomputing cleanly
        for (SideState st : sides.values()) {
            st.pointDeductions = 0.0;
            st.opponentAwardedPoints = 0.0;
            st.timePenaltyMs = 0L;
            st.penaltyPoints = 0.0;
            st.effectivePenaltyCounts.clear();
            if (!"DQ".equals(st.status)) {
                st.dqTriggered = false;
                st.dqReason = null;
            }
        }

        EventRules.DqRules dqRules = scoringCfg.dqRules() != null
            ? scoringCfg.dqRules() : EventRules.DqRules.defaults();

        for (Map.Entry<String, SideState> entry : sides.entrySet()) {
            String sideKey = entry.getKey();
            SideState st = entry.getValue();

            // Start with direct counts as working counts
            Map<String, Integer> working = new LinkedHashMap<>(st.directPenaltyCounts);

            // Apply generic N of A -> M of B conversion chains (bounded passes to prevent cycles)
            int maxPasses = Math.max(1, conversions.size() + 1);
            for (int pass = 0; pass < maxPasses; pass++) {
                boolean changed = false;
                for (EventRules.PenaltyConversion conv : conversions) {
                    if (conv.sourcePenaltyId() == null || conv.targetPenaltyId() == null || conv.sourceCount() <= 0 || conv.targetCount() <= 0) {
                        continue;
                    }
                    int srcCount = working.getOrDefault(conv.sourcePenaltyId(), 0);
                    if (srcCount >= conv.sourceCount()) {
                        int batches = srcCount / conv.sourceCount();
                        int remainder = srcCount % conv.sourceCount();
                        working.put(conv.sourcePenaltyId(), remainder);
                        working.merge(conv.targetPenaltyId(), batches * conv.targetCount(), Integer::sum);
                        changed = true;
                    }
                }
                if (!changed) break;
            }

            st.effectivePenaltyCounts.putAll(working);

            // Apply effects & weights strictly from post-conversion working counts (No Double-Counting Invariant)
            for (Map.Entry<String, Integer> pe : working.entrySet()) {
                String penId = pe.getKey();
                int count = pe.getValue();
                if (count <= 0) continue;

                EventRules.PenaltyAction action = penaltyActionMap.get(penId);
                if (action == null) continue;

                st.penaltyPoints += count * action.penaltyWeight();

                String effect = action.effectType() != null ? action.effectType().toUpperCase(Locale.ROOT) : "WARNING_ONLY";
                switch (effect) {
                    case "DEDUCT_POINTS" -> st.pointDeductions += count * action.value();
                    case "AWARD_OPPONENT_POINTS" -> {
                        String opp = oppositeSide(sideKey);
                        if (opp != null && sides.containsKey(opp)) {
                            sides.get(opp).opponentAwardedPoints += count * action.value();
                        }
                    }
                    case "ADD_TIME_MS" -> st.timePenaltyMs += count * action.effectiveDeltaMs();
                    case "DISQUALIFY" -> {
                        st.dqTriggered = true;
                        st.dqReason = "PENALTY_DISQUALIFY:" + action.label();
                    }
                    default -> {
                        // WARNING_ONLY
                    }
                }

                // DQ Trigger #1: Per-type count cap
                if (action.maxCountBeforeDq() != null && count >= action.maxCountBeforeDq()) {
                    st.dqTriggered = true;
                    st.dqReason = "MAX_COUNT:" + action.label() + " (" + count + "/" + action.maxCountBeforeDq() + ")";
                }
            }

            // Also check DQ Trigger #1 against raw direct counts for penalties without conversion
            for (Map.Entry<String, Integer> pe : st.directPenaltyCounts.entrySet()) {
                EventRules.PenaltyAction action = penaltyActionMap.get(pe.getKey());
                if (action != null && action.maxCountBeforeDq() != null && pe.getValue() >= action.maxCountBeforeDq()) {
                    st.dqTriggered = true;
                    st.dqReason = "MAX_COUNT:" + action.label() + " (" + pe.getValue() + "/" + action.maxCountBeforeDq() + ")";
                }
            }

            // DQ Trigger #2: Specific penalty-point threshold (non-double-counted)
            if (dqRules.maxPenaltyPointsBeforeDq() != null && st.penaltyPoints >= dqRules.maxPenaltyPointsBeforeDq()) {
                st.dqTriggered = true;
                st.dqReason = "MAX_PENALTY_POINTS (" + st.penaltyPoints + "/" + dqRules.maxPenaltyPointsBeforeDq() + ")";
            }

            // DQ Trigger #3: Max total penalties across all types
            if (dqRules.maxTotalPenaltiesBeforeDq() != null && st.totalRawPenalties >= dqRules.maxTotalPenaltiesBeforeDq()) {
                st.dqTriggered = true;
                st.dqReason = "MAX_TOTAL_PENALTIES (" + st.totalRawPenalties + "/" + dqRules.maxTotalPenaltiesBeforeDq() + ")";
            }
        }
    }

    private static double computeSideScore(
        SideState st,
        EventRules.ScoringRules scoringCfg,
        EventRules.JudgingConfig judgingCfg,
        String scoringMode
    ) {
        if ("PANEL_JUDGED".equalsIgnoreCase(scoringMode) && !st.judgeScores.isEmpty()) {
            List<Double> vals = new ArrayList<>(st.judgeScores.values());
            Collections.sort(vals);
            if (judgingCfg.dropHighLow() && vals.size() >= 3) {
                vals = vals.subList(1, vals.size() - 1);
            }
            double sum = 0.0;
            for (double v : vals) sum += v;
            double adjusted = sum - st.pointDeductions;
            if (!scoringCfg.allowNegativeScores()) {
                adjusted = Math.max(0.0, adjusted);
            }
            return round2(adjusted);
        }
        if ("JUDGE_DECISION".equalsIgnoreCase(scoringMode)) {
            return st.judgeFlags;
        }
        double base = st.hasDirectScore ? st.directScore : st.rawPoints;
        double total = base + st.opponentAwardedPoints - st.pointDeductions;
        if (!scoringCfg.allowNegativeScores()) {
            total = Math.max(0.0, total);
        }
        return round2(total);
    }

    private static String resolveWinnerFromMode(
        EventRules rules,
        Map<String, SideState> sides,
        double redScore,
        double blueScore,
        ObjectNode participants
    ) {
        JsonNode redNode = participants.get("red");
        JsonNode blueNode = participants.get("blue");
        if (blueNode != null && "BYE".equalsIgnoreCase(blueNode.path("publicDisplayName").asString(""))) return "red";
        if (redNode != null && "BYE".equalsIgnoreCase(redNode.path("publicDisplayName").asString(""))) return "blue";

        SideState red = sides.get("red");
        SideState blue = sides.get("blue");

        if ("TIME_ONLY".equalsIgnoreCase(rules.scoringMode())) {
            Long redTime = red.rawElapsedMs != null ? red.rawElapsedMs + red.timePenaltyMs : null;
            Long blueTime = blue.rawElapsedMs != null ? blue.rawElapsedMs + blue.timePenaltyMs : null;
            boolean asc = rules.groupConfig() == null || !"DESC".equalsIgnoreCase(rules.groupConfig().rankOrder());
            if (redTime != null && blueTime == null) return "red";
            if (blueTime != null && redTime == null) return "blue";
            if (redTime != null) {
                if (asc) return redTime <= blueTime ? "red" : "blue";
                return redTime >= blueTime ? "red" : "blue";
            }
        }

        if (rules.clockConfig() != null && "BEST_OF_ROUNDS".equalsIgnoreCase(rules.clockConfig().roundScoringMode())) {
            if (red.roundsWon != blue.roundsWon) {
                return red.roundsWon > blue.roundsWon ? "red" : "blue";
            }
        }

        if ("JUDGE_DECISION".equalsIgnoreCase(rules.scoringMode())) {
            if (red.judgeFlags != blue.judgeFlags) {
                return red.judgeFlags > blue.judgeFlags ? "red" : "blue";
            }
        }

        return redScore >= blueScore ? "red" : "blue";
    }

    private static double resolvePointDelta(JsonNode payload, Map<String, EventRules.PointAction> pointActionMap) {
        String actionId = payload.hasNonNull("actionId") ? payload.get("actionId").asString() : null;
        if (actionId != null && pointActionMap.containsKey(actionId)) {
            return pointActionMap.get(actionId).delta();
        }
        return payload.path("delta").asDouble(0.0);
    }

    private static String normalizeSide(String rawSide, EventRules rules) {
        if (rawSide == null || rawSide.isBlank()) {
            return "ONE_AT_A_TIME".equalsIgnoreCase(rules.matchupCadence()) ? "active" : "red";
        }
        return rawSide.trim().toLowerCase(Locale.ROOT);
    }

    private static String oppositeSide(String side) {
        if ("red".equalsIgnoreCase(side)) return "blue";
        if ("blue".equalsIgnoreCase(side)) return "red";
        return null;
    }

    private static void mergeClockFields(ObjectNode target, JsonNode source) {
        for (var entry : source.properties()) {
            target.set(entry.getKey(), entry.getValue().deepCopy());
        }
    }

    private static ObjectNode ensureLanes(ObjectNode clock, ObjectMapper objectMapper) {
        if (clock.has("lanes") && clock.get("lanes").isObject()) {
            return (ObjectNode) clock.get("lanes");
        }
        ObjectNode lanes = objectMapper.createObjectNode();
        for (String key : List.of("red", "blue")) {
            ObjectNode lane = objectMapper.createObjectNode();
            lane.put("running", false);
            lane.put("elapsedMs", 0L);
            lane.put("stopped", false);
            lanes.set(key, lane);
        }
        clock.set("lanes", lanes);
        return lanes;
    }

    private static ObjectNode ensureInjuryNode(ObjectNode clock, ObjectMapper objectMapper, EventRules.InjuryTimeoutConfig cfg) {
        if (clock.has("injuryTimeout") && clock.get("injuryTimeout").isObject()) {
            return (ObjectNode) clock.get("injuryTimeout");
        }
        ObjectNode node = objectMapper.createObjectNode();
        node.put("active", false);
        node.put("enabled", cfg.enabled());
        node.put("durationMs", Math.max(0L, cfg.durationSec() * 1000L));
        node.put("remainingMs", Math.max(0L, cfg.durationSec() * 1000L));
        node.putNull("side");
        clock.set("injuryTimeout", node);
        return node;
    }

    private static void putCleanNumber(ObjectNode node, String field, double value) {
        double rounded = round2(value);
        if (rounded == Math.rint(rounded)) {
            node.put(field, (long) rounded);
        } else {
            node.put(field, rounded);
        }
    }

    private static String normalizeAttemptSide(String rawSide, EventRules rules) {
        if (rawSide == null || rawSide.isBlank()) {
            return "ONE_AT_A_TIME".equalsIgnoreCase(rules.matchupCadence()) ? "active" : "red";
        }
        String trimmed = rawSide.trim().toLowerCase(Locale.ROOT);
        if ("a".equals(trimmed)) return "ONE_AT_A_TIME".equalsIgnoreCase(rules.matchupCadence()) ? "active" : "red";
        if ("b".equals(trimmed)) return "blue";
        return trimmed;
    }

    private static void applyVoteToMatchingSide(Map<String, SideState> sides, ObjectNode participants, String competitorId, int votes) {
        for (Map.Entry<String, SideState> entry : sides.entrySet()) {
            JsonNode sideNode = participants.get(entry.getKey());
            if (sideNode != null && sideNode.isObject()) {
                String personId = sideNode.path("personId").asString("");
                String compId = sideNode.path("competitorId").asString("");
                if (competitorId.equals(personId) || competitorId.equals(compId)) {
                    entry.getValue().tieBreakVotes = votes;
                }
            }
        }
    }

    public static double computeCompletionPct(int completedCount, int declaredCount) {
        if (declaredCount <= 0) {
            return 0.0;
        }
        double pct = Math.min(100.0, (completedCount * 100.0) / declaredCount);
        return BigDecimal.valueOf(pct).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
