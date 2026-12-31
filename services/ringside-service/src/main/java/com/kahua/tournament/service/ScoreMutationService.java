package com.kahua.tournament.service;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.model.EventRules;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ScoreMutationService {

    private final ScoreEventRepository scoreEventRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final DivisionRepository divisionRepository;
    private final EventConfigRepository eventConfigRepository;
    private final EffectiveRulesResolver effectiveRulesResolver;
    private final TournamentSseService sseService;
    private final TrackerEventClient trackerEventClient;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public static class StateConflictException extends RuntimeException {
        private final ConflictResponse conflict;
        public StateConflictException(ConflictResponse conflict) {
            super(conflict.message());
            this.conflict = conflict;
        }
        public ConflictResponse getConflict() {
            return conflict;
        }
    }

    public record ScoreEventPersistedEvent(ScoreEvent event) {}

    @Transactional
    public BatchScoreEventResponse processBatch(UUID orgId, UUID tournamentId, UUID actorUserId, BatchScoreEventRequest request) {
        List<ScoreEventResult> results = new ArrayList<>();
        long nextSeq = scoreEventRepository.findMaxSeqNoByTournamentId(tournamentId) + 1;

        for (ScoreEventCommand cmd : request.events()) {
            Optional<ScoreEvent> existing = scoreEventRepository.findByIdempotencyKey(cmd.idempotencyKey());
            if (existing.isPresent()) {
                ScoreEvent ev = existing.get();
                Long currentVer = ev.getMatchId() != null
                    ? matchOrHeatRepository.findById(ev.getMatchId()).map(MatchOrHeat::getStateVersion).orElse(null)
                    : null;
                results.add(new ScoreEventResult(cmd.idempotencyKey(), ev.getId(), ev.getSeqNo(), true, currentVer));
                continue;
            }

            MatchOrHeat match = null;
            String previousStatus = null;
            if (cmd.matchId() != null) {
                match = matchOrHeatRepository.findByIdAndOrgId(cmd.matchId(), orgId)
                    .orElseThrow(() -> new IllegalArgumentException("Match not found: " + cmd.matchId()));

                if (cmd.expectedStateVersion() != null && match.getStateVersion() != cmd.expectedStateVersion()) {
                    throw new StateConflictException(new ConflictResponse(
                        "Match state was modified by another operator",
                        match.getId(),
                        match.getStateVersion(),
                        match.getParticipantsJson(),
                        match.getClockStateJson()
                    ));
                }

                // Strict In-Progress Switch Lock validation
                if ("MATCH_SWITCH_REQUESTED".equalsIgnoreCase(cmd.eventType())
                    || "MATCH_LOADED".equalsIgnoreCase(cmd.eventType())) {
                    assertNoOtherLiveMatchInDivision(match.getDivisionRunId(), match.getId());
                }

                // Pre-Break Declarations Lock enforcement for ATTEMPT_RATIO
                if ("ATTEMPT_COMPLETED_UPDATED".equalsIgnoreCase(cmd.eventType())
                    || "ATTEMPT_DECLARED".equalsIgnoreCase(cmd.eventType())) {
                    DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(match.getDivisionRunId(), orgId).orElse(null);
                    if (divRun != null) {
                        EventRules preCheckRules = resolveRulesForDivisionRun(match.getDivisionRunId(), orgId);
                        boolean isAttemptRatio = "ATTEMPT_RATIO".equalsIgnoreCase(preCheckRules.scoringMode());
                        boolean requirePreLock = preCheckRules.attemptRatioConfig() == null
                            || preCheckRules.attemptRatioConfig().requirePreBreakDeclarations();
                        if (isAttemptRatio && requirePreLock) {
                            if ("ATTEMPT_COMPLETED_UPDATED".equalsIgnoreCase(cmd.eventType()) && !divRun.isDeclarationsLocked()) {
                                throw new StateConflictException(new ConflictResponse(
                                    "Cannot record broken/completed attempts before all competitors' attempted counts are declared and locked.",
                                    match.getId(),
                                    match.getStateVersion(),
                                    match.getParticipantsJson(),
                                    match.getClockStateJson()
                                ));
                            }
                            if ("ATTEMPT_DECLARED".equalsIgnoreCase(cmd.eventType()) && divRun.isDeclarationsLocked()) {
                                throw new StateConflictException(new ConflictResponse(
                                    "Declarations are locked for this division; attempted counts cannot be modified after breaking starts.",
                                    match.getId(),
                                    match.getStateVersion(),
                                    match.getParticipantsJson(),
                                    match.getClockStateJson()
                                ));
                            }
                        }
                    }
                }

                previousStatus = match.getStatus();
            }

            ScoreEvent saved = scoreEventRepository.saveAndFlush(ScoreEvent.builder()
                .orgId(orgId)
                .tournamentId(tournamentId)
                .ringId(cmd.ringId())
                .matchId(cmd.matchId())
                .seqNo(nextSeq++)
                .eventType(cmd.eventType())
                .payloadJson(cmd.payload() != null ? cmd.payload() : objectMapper.createObjectNode())
                .reasonCode(cmd.reasonCode())
                .idempotencyKey(cmd.idempotencyKey())
                .actorUserId(actorUserId)
                .createdAtUtc(Instant.now())
                .build());

            Long newStateVersion = null;
            boolean emitStarted = false;
            boolean emitCompleted = false;
            boolean emitResultOverridden = false;
            String completedWinReason = null;
            UUID completedWinnerId = null;
            if (match != null) {
                EventRules rules = resolveRulesForDivisionRun(match.getDivisionRunId(), orgId);
                List<ScoreEvent> matchLedger = scoreEventRepository.findByMatchIdOrderBySeqNoAsc(match.getId());

                // Legacy direct snapshot passthrough when no scoring event math is present
                if (cmd.payload() != null && cmd.payload().has("participantsSnapshot")
                    && !"MATCH_FINALIZED".equalsIgnoreCase(cmd.eventType())
                    && !"DQ_APPLIED".equalsIgnoreCase(cmd.eventType())) {
                    match.setParticipantsJson(cmd.payload().get("participantsSnapshot"));
                } else {
                    ObjectNode initialClock = effectiveRulesResolver.buildInitialClockStateJson(rules);
                    MatchStateReducer.ReducedMatchState reduced = MatchStateReducer.reduce(
                        rules,
                        match.getParticipantsJson(),
                        initialClock,
                        "COMPLETED".equals(previousStatus) ? "COMPLETED" : "PENDING",
                        matchLedger,
                        objectMapper
                    );

                    match.setParticipantsJson(reduced.participantsJson());
                    match.setClockStateJson(reduced.clockStateJson());
                    if (!"PENDING".equals(reduced.matchStatus()) || "PENDING".equals(previousStatus)) {
                        match.setStatus(reduced.matchStatus());
                    }

                    boolean newlyCompleted = "COMPLETED".equals(reduced.matchStatus())
                        && (!"COMPLETED".equals(previousStatus)
                            || "MATCH_FINALIZED".equalsIgnoreCase(cmd.eventType())
                            || "DQ_APPLIED".equalsIgnoreCase(cmd.eventType())
                            || "MEDICAL_FORFEIT".equalsIgnoreCase(cmd.eventType()));

                    boolean nowLive = "LIVE".equalsIgnoreCase(reduced.matchStatus()) || "IN_PROGRESS".equalsIgnoreCase(reduced.matchStatus());
                    boolean wasLive = "LIVE".equalsIgnoreCase(previousStatus) || "IN_PROGRESS".equalsIgnoreCase(previousStatus);
                    if (nowLive && !wasLive) {
                        emitStarted = true;
                    }
                    if (newlyCompleted) {
                        completedWinReason = reduced.winReason();
                        if ("COMPLETED".equals(previousStatus)) {
                            emitResultOverridden = true;
                        } else {
                            emitCompleted = true;
                        }
                    }

                    if (newlyCompleted && reduced.winnerSide() != null) {
                        UUID winnerPersonId = resolveSidePersonId(match, reduced.participantsJson(), reduced.winnerSide());
                        match.setWinnerPersonId(winnerPersonId);
                        completedWinnerId = winnerPersonId;

                        if (match.getNextMatchId() != null) {
                            advanceCompetitorToMatch(
                                match.getNextMatchId(),
                                match.getPositionInRound(),
                                reduced.participantsJson().get(reduced.winnerSide()),
                                winnerPersonId
                            );
                        }
                        if (match.getLoserNextMatchId() != null) {
                            boolean isDisciplinaryDq = "DQ".equalsIgnoreCase(reduced.winReason());
                            boolean dqDrops = rules.bracketConfig() != null && rules.bracketConfig().dqDropsToLosers();
                            if (!isDisciplinaryDq || dqDrops) {
                                String loserSide = "red".equals(reduced.winnerSide()) ? "blue" : "red";
                                UUID loserPersonId = resolveSidePersonId(match, reduced.participantsJson(), loserSide);
                                advanceCompetitorToMatch(
                                    match.getLoserNextMatchId(),
                                    match.getPositionInRound(),
                                    reduced.participantsJson().get(loserSide),
                                    loserPersonId
                                );
                            }
                        }
                    }
                }

                match.setUpdatedAtUtc(Instant.now());
                MatchOrHeat savedMatch = matchOrHeatRepository.saveAndFlush(match);
                newStateVersion = savedMatch.getStateVersion();

                // Emit ONLY match lifecycle milestones — never per-click score/penalty/timeout/undo ticks.
                if (emitStarted || emitCompleted || emitResultOverridden) {
                    emitMatchMilestone(orgId, actorUserId, saved, savedMatch, emitStarted, emitCompleted, emitResultOverridden, completedWinnerId, completedWinReason);
                }
            }

            sseService.broadcast(saved);
            eventPublisher.publishEvent(new ScoreEventPersistedEvent(saved));

            results.add(new ScoreEventResult(cmd.idempotencyKey(), saved.getId(), saved.getSeqNo(), false, newStateVersion));
        }

        return new BatchScoreEventResponse(results);
    }

    /**
     * Strict In-Progress Switch Lock: disallows switching to another match while another match
     * in the same division is currently LIVE / IN_PROGRESS.
     */
    public void assertNoOtherLiveMatchInDivision(UUID divisionRunId, UUID targetMatchId) {
        List<MatchOrHeat> matches = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(divisionRunId);
        for (MatchOrHeat m : matches) {
            if (!m.getId().equals(targetMatchId)
                && ("LIVE".equalsIgnoreCase(m.getStatus()) || "IN_PROGRESS".equalsIgnoreCase(m.getStatus()))) {
                throw new StateConflictException(new ConflictResponse(
                    "Cannot switch matches while match " + m.getId() + " is IN_PROGRESS. Finalize or reset the active match first.",
                    m.getId(),
                    m.getStateVersion(),
                    m.getParticipantsJson(),
                    m.getClockStateJson()
                ));
            }
        }
    }

    private void emitMatchMilestone(
        UUID orgId,
        UUID actorUserId,
        ScoreEvent triggerEvent,
        MatchOrHeat match,
        boolean started,
        boolean completed,
        boolean resultOverridden,
        UUID winnerPersonId,
        String winReason
    ) {
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(match.getDivisionRunId(), orgId).orElse(null);
        UUID divId = divRun != null && divRun.getDivisionId() != null ? divRun.getDivisionId() : match.getDivisionRunId();
        boolean isBracket = divRun == null || TrackerEventClient.isBracketRun(divRun.getBracketType());
        String actorId = actorUserId != null ? actorUserId.toString() : null;
        String actorType = actorUserId != null ? "USER" : "SERVICE";
        List<String> roles = actorUserId != null ? List.of("OPERATOR") : List.of("SERVICE");

        if (started) {
            trackerEventClient.emitMatchHop(
                orgId, divId, match.getDivisionRunId(), isBracket, match.getId(),
                "STARTED", "ADVANCE", match.getStatus(),
                actorId, actorType, roles,
                "MATCH_STARTED", "Match started on ring",
                "start:" + triggerEvent.getId(),
                null, java.util.Map.of("matchId", match.getId().toString(), "status", match.getStatus(), "roundNumber", match.getRoundNumber())
            );
        }
        if (completed || resultOverridden) {
            java.util.Map<String, Object> rollup = new java.util.LinkedHashMap<>();
            rollup.put("matchId", match.getId().toString());
            rollup.put("status", match.getStatus());
            rollup.put("roundNumber", match.getRoundNumber());
            if (winnerPersonId != null) rollup.put("winnerPersonId", winnerPersonId.toString());
            if (winReason != null && !winReason.isBlank()) rollup.put("winReason", winReason);
            if (match.getNextMatchId() != null) rollup.put("nextMatchId", match.getNextMatchId().toString());
            if (resultOverridden) {
                trackerEventClient.emitMatchHop(
                    orgId, divId, match.getDivisionRunId(), isBracket, match.getId(),
                    "RESULT_OVERRIDDEN", "ADVANCE", match.getStatus(),
                    actorId, actorType, roles,
                    triggerEvent.getReasonCode() != null ? triggerEvent.getReasonCode() : "RESULT_OVERRIDE",
                    "Official match result overridden",
                    "override:" + triggerEvent.getId(),
                    null, rollup
                );
            } else {
                trackerEventClient.emitMatchHop(
                    orgId, divId, match.getDivisionRunId(), isBracket, match.getId(),
                    "COMPLETED", "COMPLETE", match.getStatus(),
                    actorId, actorType, roles,
                    winReason != null && !winReason.isBlank() ? winReason : "MATCH_COMPLETED",
                    "Official match outcome recorded",
                    "complete:" + triggerEvent.getId(),
                    null, rollup
                );
            }
        }
    }

    public EventRules resolveRulesForDivisionRun(UUID divisionRunId, UUID orgId) {
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId).orElse(null);
        if (divRun == null) {
            return EventRules.defaults();
        }
        Division division = divRun.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(divRun.getDivisionId(), orgId).orElse(null)
            : null;
        EventConfig eventConfig = divRun.getEventConfigId() != null
            ? eventConfigRepository.findById(divRun.getEventConfigId()).orElse(null)
            : null;
        return effectiveRulesResolver.resolveForDivisionRun(eventConfig, division, divRun);
    }

    private UUID resolveSidePersonId(MatchOrHeat match, ObjectNode participants, String side) {
        UUID personId = "red".equals(side) ? match.getCompetitor1PersonId() : match.getCompetitor2PersonId();
        if (personId == null && participants.has(side) && participants.get(side).hasNonNull("personId")) {
            try {
                personId = UUID.fromString(participants.get(side).get("personId").asString(""));
            } catch (Exception ignored) {
                // ignore malformed UUID
            }
        }
        return personId;
    }

    private void advanceCompetitorToMatch(UUID targetMatchId, int feederPosition, JsonNode competitorNode, UUID personId) {
        if (competitorNode == null || !competitorNode.isObject()) return;
        matchOrHeatRepository.findById(targetMatchId).ifPresent(nextMatch -> {
            ObjectNode nextParticipants = nextMatch.getParticipantsJson() != null && nextMatch.getParticipantsJson().isObject()
                ? (ObjectNode) nextMatch.getParticipantsJson().deepCopy()
                : objectMapper.createObjectNode();

            String targetSlot = (feederPosition % 2 == 1) ? "red" : "blue";
            if (personId != null) {
                if ("red".equals(targetSlot)) nextMatch.setCompetitor1PersonId(personId);
                else nextMatch.setCompetitor2PersonId(personId);
            }
            ObjectNode advancedCompetitor = (ObjectNode) competitorNode.deepCopy();
            advancedCompetitor.put("score", 0);
            advancedCompetitor.put("warnings", 0);
            advancedCompetitor.put("roundsWon", 0);
            advancedCompetitor.put("totalPenalties", 0);
            advancedCompetitor.put("penaltyPoints", 0);
            advancedCompetitor.put("dqTriggered", false);
            advancedCompetitor.put("status", "ACTIVE");
            nextParticipants.set(targetSlot, advancedCompetitor);

            nextMatch.setParticipantsJson(nextParticipants);
            if (nextParticipants.has("red") && nextParticipants.has("blue")) {
                String redName = nextParticipants.get("red").path("publicDisplayName").asString("TBD");
                String blueName = nextParticipants.get("blue").path("publicDisplayName").asString("TBD");
                if (!"TBD".equals(redName) && !"TBD".equals(blueName) && "PENDING".equals(nextMatch.getStatus())) {
                    nextMatch.setStatus("STAGED");
                }
            }
            nextMatch.setUpdatedAtUtc(Instant.now());
            matchOrHeatRepository.save(nextMatch);
        });
    }
}
