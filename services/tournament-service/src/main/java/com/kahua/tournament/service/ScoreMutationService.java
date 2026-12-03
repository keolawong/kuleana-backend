package com.kahua.tournament.service;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.MatchOrHeat;
import com.kahua.tournament.entity.ScoreEvent;
import com.kahua.tournament.repository.MatchOrHeatRepository;
import com.kahua.tournament.repository.ScoreEventRepository;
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
    private final TournamentSseService sseService;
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

            Long newStateVersion = null;
            if (cmd.matchId() != null) {
                MatchOrHeat match = matchOrHeatRepository.findByIdAndOrgId(cmd.matchId(), orgId)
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

                applyEventToMatch(match, cmd.eventType(), cmd.payload());
                match.setUpdatedAtUtc(Instant.now());
                MatchOrHeat savedMatch = matchOrHeatRepository.saveAndFlush(match);
                newStateVersion = savedMatch.getStateVersion();
            }

            ScoreEvent saved = scoreEventRepository.save(ScoreEvent.builder()
                .orgId(orgId)
                .tournamentId(tournamentId)
                .ringId(cmd.ringId())
                .matchId(cmd.matchId())
                .seqNo(nextSeq++)
                .eventType(cmd.eventType())
                .payloadJson(cmd.payload())
                .reasonCode(cmd.reasonCode())
                .idempotencyKey(cmd.idempotencyKey())
                .actorUserId(actorUserId)
                .createdAtUtc(Instant.now())
                .build());

            sseService.broadcast(saved);
            eventPublisher.publishEvent(new ScoreEventPersistedEvent(saved));

            results.add(new ScoreEventResult(cmd.idempotencyKey(), saved.getId(), saved.getSeqNo(), false, newStateVersion));
        }

        return new BatchScoreEventResponse(results);
    }

    private void applyEventToMatch(MatchOrHeat match, String eventType, JsonNode payload) {
        if (payload == null) return;

        if ("CLOCK_SYNC".equals(eventType) || "TIMER_START".equals(eventType) || "TIMER_PAUSE".equals(eventType)) {
            match.setClockStateJson(payload);
            if ("TIMER_START".equals(eventType) && "PENDING".equals(match.getStatus())) {
                match.setStatus("LIVE");
            }
            return;
        }

        if ("MATCH_FINALIZED".equals(eventType) || "DQ_APPLIED".equals(eventType)) {
            match.setStatus("COMPLETED");
            ObjectNode root = payload.has("participantsSnapshot") && payload.get("participantsSnapshot").isObject()
                ? (ObjectNode) payload.get("participantsSnapshot").deepCopy()
                : (match.getParticipantsJson() != null && match.getParticipantsJson().isObject()
                    ? (ObjectNode) match.getParticipantsJson().deepCopy()
                    : objectMapper.createObjectNode());

            String winnerSide = determineWinnerSide(eventType, payload, root);
            UUID winnerPersonId = null;
            if (winnerSide != null) {
                root.put("winnerSide", winnerSide);
                winnerPersonId = "red".equals(winnerSide) ? match.getCompetitor1PersonId() : match.getCompetitor2PersonId();
                if (winnerPersonId == null && root.has(winnerSide) && root.get(winnerSide).has("personId")) {
                    try { winnerPersonId = UUID.fromString(root.get(winnerSide).get("personId").asString("")); } catch (Exception ignored) {}
                }
                match.setWinnerPersonId(winnerPersonId);
            }
            match.setParticipantsJson(root);

            if (winnerSide != null && match.getNextMatchId() != null) {
                advanceCompetitorToMatch(match.getNextMatchId(), match.getPositionInRound(), root.get(winnerSide), winnerPersonId);
            }
            if (winnerSide != null && match.getLoserNextMatchId() != null) {
                String loserSide = "red".equals(winnerSide) ? "blue" : "red";
                UUID loserPersonId = "red".equals(loserSide) ? match.getCompetitor1PersonId() : match.getCompetitor2PersonId();
                advanceCompetitorToMatch(match.getLoserNextMatchId(), match.getPositionInRound(), root.get(loserSide), loserPersonId);
            }
            return;
        }

        if (payload.has("participantsSnapshot")) {
            match.setParticipantsJson(payload.get("participantsSnapshot"));
            return;
        }

        if ("SCORE_AWARDED".equals(eventType) || "PENALTY".equals(eventType) || "UNDO".equals(eventType)) {
            ObjectNode root = match.getParticipantsJson() != null && match.getParticipantsJson().isObject()
                ? (ObjectNode) match.getParticipantsJson().deepCopy()
                : objectMapper.createObjectNode();

            if (payload.has("side") && payload.has("delta")) {
                String side = payload.get("side").asString();
                int delta = payload.get("delta").asInt();
                ObjectNode sideNode = root.has(side) && root.get(side).isObject()
                    ? (ObjectNode) root.get(side)
                    : objectMapper.createObjectNode();
                int currentScore = sideNode.has("score") ? sideNode.get("score").asInt() : 0;
                sideNode.put("score", Math.max(0, currentScore + delta));
                root.set(side, sideNode);
            }
            match.setParticipantsJson(root);
        }
    }

    private String determineWinnerSide(String eventType, JsonNode payload, ObjectNode participants) {
        if ("DQ_APPLIED".equals(eventType) && payload.has("side")) {
            String dqSide = payload.get("side").asString("");
            return "red".equalsIgnoreCase(dqSide) ? "blue" : "red";
        }
        if (payload.has("winnerSide")) {
            return payload.get("winnerSide").asString();
        }
        JsonNode red = participants.get("red");
        JsonNode blue = participants.get("blue");
        if (blue != null && "BYE".equalsIgnoreCase(blue.path("publicDisplayName").asString(""))) {
            return "red";
        }
        if (red != null && "BYE".equalsIgnoreCase(red.path("publicDisplayName").asString(""))) {
            return "blue";
        }
        int redScore = red != null ? red.path("score").asInt(0) : 0;
        int blueScore = blue != null ? blue.path("score").asInt(0) : 0;
        return redScore >= blueScore ? "red" : "blue";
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
