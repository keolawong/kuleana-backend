package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.ScoreMutationService;
import com.kahua.tournament.service.TournamentSseService;
import com.kuleanasystems.security.TenantSecurityUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
public class OperatorRingController {

    private final RingRepository ringRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final EventConfigRepository eventConfigRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;
    private final ScoreMutationService scoreMutationService;
    private final TournamentSseService sseService;
    private final ObjectMapper objectMapper;

    @GetMapping("/{tournamentId}/rings/{ringId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR', 'JUDGE')")
    public ResponseEntity<?> getRingState(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Ring ring = ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));

        List<DivisionRun> queue = divisionRunRepository.findByRingIdOrderBySequenceOrderAsc(ringId);
        DivisionRun activeDiv = ring.getActiveDivisionRunId() != null
            ? queue.stream().filter(d -> d.getId().equals(ring.getActiveDivisionRunId())).findFirst().orElse(null)
            : null;
        EventConfig config = (activeDiv != null && activeDiv.getEventConfigId() != null)
            ? eventConfigRepository.findById(activeDiv.getEventConfigId()).orElse(null)
            : null;
        List<CompetitorEntry> competitors = activeDiv != null
            ? competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(activeDiv.getId())
            : List.of();
        List<MatchOrHeat> matches = activeDiv != null
            ? ensureFullBracket(orgId, activeDiv, competitors)
            : List.of();

        return ResponseEntity.ok(Map.of(
            "ring", ring,
            "divisionQueue", queue,
            "activeDivision", activeDiv != null ? activeDiv : Map.of(),
            "eventConfig", config != null ? config : Map.of(),
            "competitors", competitors,
            "matches", matches
        ));
    }

    @PostMapping("/{tournamentId}/events/batch")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR', 'JUDGE')")
    public ResponseEntity<?> submitEvents(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @Valid @RequestBody BatchScoreEventRequest request,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        try {
            BatchScoreEventResponse response = scoreMutationService.processBatch(orgId, tournamentId, null, request);
            return ResponseEntity.ok(response);
        } catch (ScoreMutationService.StateConflictException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(conflict.getConflict());
        }
    }

    @PatchMapping("/{tournamentId}/competitors/{competitorId}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<CompetitorEntry> updateCompetitorStatus(
        @PathVariable UUID tournamentId,
        @PathVariable UUID competitorId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, String> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        CompetitorEntry entry = competitorEntryRepository.findByIdAndOrgId(competitorId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Competitor not found"));
        entry.setStatus(body.getOrDefault("status", entry.getStatus()));
        return ResponseEntity.ok(competitorEntryRepository.save(entry));
    }

    @PostMapping("/{tournamentId}/rings/{ringId}/start-division/{divisionRunId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<DivisionRun> startDivisionOnRing(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Ring ring = ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        DivisionRun div = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        EventConfig cfg = div.getEventConfigId() != null
            ? eventConfigRepository.findById(div.getEventConfigId()).orElse(null)
            : null;

        if (div.getRulesLockedAtUtc() == null && cfg != null) {
            div.setLockedRulesJson(cfg.getRulesJson());
            div.setRulesLockedAtUtc(Instant.now());
        }
        div.setRingId(ring.getId());
        div.setStatus("IN_PROGRESS");
        div.setUpdatedAtUtc(Instant.now());
        divisionRunRepository.save(div);

        ring.setActiveDivisionRunId(div.getId());
        ring.setStatus("ACTIVE");
        ring.setUpdatedAtUtc(Instant.now());
        ringRepository.save(ring);

        if (matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(div.getId()).isEmpty()) {
            List<CompetitorEntry> comps = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(div.getId());
            generateFullBracket(orgId, div, comps);
        } else {
            List<CompetitorEntry> comps = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(div.getId());
            ensureFullBracket(orgId, div, comps);
        }

        return ResponseEntity.ok(div);
    }

    private List<MatchOrHeat> ensureFullBracket(UUID orgId, DivisionRun div, List<CompetitorEntry> comps) {
        List<MatchOrHeat> existing = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(div.getId());
        if (existing.isEmpty()) {
            return comps.size() >= 2 ? generateFullBracket(orgId, div, comps) : List.of();
        }
        boolean normalized = false;
        for (MatchOrHeat m : existing) {
            if (com.kahua.tournament.service.MatchParticipantsHelper.normalizeMatch(m, objectMapper)) {
                matchOrHeatRepository.save(m);
                normalized = true;
            }
        }
        if (normalized) {
            existing = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(div.getId());
        }
        int round1Count = (int) existing.stream().filter(m -> m.getRoundNumber() == 1).count();
        boolean hasHigherRounds = existing.stream().anyMatch(m -> m.getRoundNumber() > 1);
        if (round1Count > 1 && !hasHigherRounds) {
            List<MatchOrHeat> r1 = existing.stream().filter(m -> m.getRoundNumber() == 1).toList();
            int totalRounds = (int) Math.ceil(Math.log(round1Count * 2) / Math.log(2));
            buildHigherRounds(orgId, div.getId(), totalRounds, r1);
            for (MatchOrHeat m : r1) {
                if ("COMPLETED".equals(m.getStatus()) && m.getNextMatchId() != null) {
                    advanceCompletedMatch(m);
                }
            }
            return matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(div.getId());
        }

        // Ensure 3rd/4th place (small final) exists if totalRounds >= 2
        int maxRound = existing.stream().mapToInt(MatchOrHeat::getRoundNumber).max().orElse(1);
        if (maxRound >= 2) {
            long finalRoundCount = existing.stream().filter(m -> m.getRoundNumber() == maxRound).count();
            if (finalRoundCount == 1) {
                MatchOrHeat bronzeMatch = matchOrHeatRepository.save(MatchOrHeat.builder()
                    .orgId(orgId)
                    .divisionRunId(div.getId())
                    .roundNumber(maxRound)
                    .positionInRound(2)
                    .status("PENDING")
                    .participantsJson(objectMapper.valueToTree(Map.of(
                        "red", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0),
                        "blue", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0)
                    )))
                    .clockStateJson(objectMapper.valueToTree(Map.of("clockStatus", "PAUSED", "remainingMs", 120000, "round", 1, "totalRounds", 2)))
                    .build());
                List<MatchOrHeat> semis = existing.stream().filter(m -> m.getRoundNumber() == maxRound - 1).toList();
                for (MatchOrHeat semi : semis) {
                    semi.setLoserNextMatchId(bronzeMatch.getId());
                    matchOrHeatRepository.save(semi);
                    if ("COMPLETED".equals(semi.getStatus())) {
                        advanceCompletedMatch(semi);
                    }
                }
                return matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(div.getId());
            }
        }
        return existing;
    }

    private List<MatchOrHeat> generateFullBracket(UUID orgId, DivisionRun div, List<CompetitorEntry> comps) {
        if (comps.size() < 2) return List.of();
        int bracketSize = 1;
        while (bracketSize < comps.size()) bracketSize *= 2;
        int totalRounds = (int) (Math.log(bracketSize) / Math.log(2));

        // Create rounds from Final down to Round 2 so nextMatchId & loserNextMatchId are known
        Map<Integer, List<MatchOrHeat>> roundsMap = new java.util.HashMap<>();
        for (int r = totalRounds; r >= 2; r--) {
            int countInRound = bracketSize >> r;
            List<MatchOrHeat> list = new java.util.ArrayList<>();
            List<MatchOrHeat> nextList = roundsMap.get(r + 1);
            for (int p = 1; p <= countInRound; p++) {
                UUID nextId = (nextList != null) ? nextList.get((p - 1) / 2).getId() : null;
                UUID loserNextId = (r == totalRounds - 1 && nextList != null && nextList.size() >= 2) ? nextList.get(1).getId() : null;
                list.add(matchOrHeatRepository.save(MatchOrHeat.builder()
                    .orgId(orgId)
                    .divisionRunId(div.getId())
                    .roundNumber(r)
                    .positionInRound(p)
                    .nextMatchId(nextId)
                    .loserNextMatchId(loserNextId)
                    .status("PENDING")
                    .participantsJson(objectMapper.valueToTree(Map.of(
                        "red", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0),
                        "blue", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0)
                    )))
                    .clockStateJson(objectMapper.valueToTree(Map.of("clockStatus", "PAUSED", "remainingMs", 120000, "round", 1, "totalRounds", 2)))
                    .build()));
            }
            // Add 3rd/4th place (small final) in Final round
            if (r == totalRounds && totalRounds >= 2) {
                list.add(matchOrHeatRepository.save(MatchOrHeat.builder()
                    .orgId(orgId)
                    .divisionRunId(div.getId())
                    .roundNumber(r)
                    .positionInRound(2)
                    .status("PENDING")
                    .participantsJson(objectMapper.valueToTree(Map.of(
                        "red", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0),
                        "blue", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0)
                    )))
                    .clockStateJson(objectMapper.valueToTree(Map.of("clockStatus", "PAUSED", "remainingMs", 120000, "round", 1, "totalRounds", 2)))
                    .build()));
            }
            roundsMap.put(r, list);
        }

        // Create Round 1 matches
        int r1Count = bracketSize / 2;
        List<MatchOrHeat> r2List = roundsMap.get(2);
        List<MatchOrHeat> r1List = new java.util.ArrayList<>();
        for (int p = 1; p <= r1Count; p++) {
            int idxA = (p - 1) * 2;
            int idxB = idxA + 1;
            CompetitorEntry red = idxA < comps.size() ? comps.get(idxA) : null;
            CompetitorEntry blue = idxB < comps.size() ? comps.get(idxB) : null;

            if (p == 2) {
                if (red != null) { red.setStatus("ON_DECK"); competitorEntryRepository.save(red); }
                if (blue != null) { blue.setStatus("ON_DECK"); competitorEntryRepository.save(blue); }
            }

            Map<String, Object> redMap = red != null
                ? Map.of("competitorId", red.getId().toString(), "publicDisplayName", red.getPublicDisplayName(), "club", red.getClubOrTeam() != null ? red.getClubOrTeam() : "", "score", 0, "warnings", 0)
                : Map.of("publicDisplayName", "BYE", "club", "", "score", 0, "warnings", 0);
            Map<String, Object> blueMap = blue != null
                ? Map.of("competitorId", blue.getId().toString(), "publicDisplayName", blue.getPublicDisplayName(), "club", blue.getClubOrTeam() != null ? blue.getClubOrTeam() : "", "score", 0, "warnings", 0)
                : Map.of("publicDisplayName", "BYE", "club", "", "score", 0, "warnings", 0);

            boolean isBye = (red == null || blue == null);
            UUID nextId = (r2List != null) ? r2List.get((p - 1) / 2).getId() : null;

            MatchOrHeat saved = matchOrHeatRepository.save(MatchOrHeat.builder()
                .orgId(orgId)
                .divisionRunId(div.getId())
                .roundNumber(1)
                .positionInRound(p)
                .nextMatchId(nextId)
                .status(isBye ? "COMPLETED" : (p == 1 ? "STAGED" : "PENDING"))
                .participantsJson(objectMapper.valueToTree(Map.of("red", redMap, "blue", blueMap)))
                .clockStateJson(objectMapper.valueToTree(Map.of("clockStatus", "PAUSED", "remainingMs", 120000, "round", 1, "totalRounds", 2)))
                .build());
            r1List.add(saved);

            if (isBye && nextId != null && red != null) {
                advanceCompletedMatch(saved);
            }
        }
        return matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(div.getId());
    }

    private List<MatchOrHeat> buildHigherRounds(UUID orgId, UUID divisionRunId, int totalRounds, List<MatchOrHeat> r1Matches) {
        Map<Integer, List<MatchOrHeat>> roundsMap = new java.util.HashMap<>();
        int bracketSize = 1 << totalRounds;
        for (int r = totalRounds; r >= 2; r--) {
            int countInRound = Math.max(1, bracketSize >> r);
            List<MatchOrHeat> list = new java.util.ArrayList<>();
            List<MatchOrHeat> nextList = roundsMap.get(r + 1);
            for (int p = 1; p <= countInRound; p++) {
                UUID nextId = (nextList != null) ? nextList.get((p - 1) / 2).getId() : null;
                list.add(matchOrHeatRepository.save(MatchOrHeat.builder()
                    .orgId(orgId)
                    .divisionRunId(divisionRunId)
                    .roundNumber(r)
                    .positionInRound(p)
                    .nextMatchId(nextId)
                    .status("PENDING")
                    .participantsJson(objectMapper.valueToTree(Map.of(
                        "red", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0),
                        "blue", Map.of("publicDisplayName", "TBD", "club", "", "score", 0, "warnings", 0)
                    )))
                    .clockStateJson(objectMapper.valueToTree(Map.of("clockStatus", "PAUSED", "remainingMs", 120000, "round", 1, "totalRounds", 2)))
                    .build()));
            }
            roundsMap.put(r, list);
        }
        List<MatchOrHeat> r2 = roundsMap.get(2);
        if (r2 != null) {
            for (int i = 0; i < r1Matches.size(); i++) {
                MatchOrHeat m = r1Matches.get(i);
                int targetIdx = Math.min(r2.size() - 1, i / 2);
                m.setNextMatchId(r2.get(targetIdx).getId());
                matchOrHeatRepository.save(m);
            }
        }
        return r2 != null ? r2 : List.of();
    }

    private void advanceCompletedMatch(MatchOrHeat completed) {
        if (completed.getNextMatchId() == null || completed.getParticipantsJson() == null) return;
        var p = completed.getParticipantsJson();
        var red = p.get("red");
        var blue = p.get("blue");
        String winnerSide = "red";
        if (blue != null && !"BYE".equalsIgnoreCase(blue.path("publicDisplayName").asString(""))) {
            int rs = red != null ? red.path("score").asInt(0) : 0;
            int bs = blue.path("score").asInt(0);
            if (bs > rs) winnerSide = "blue";
        }
        var winnerNode = p.get(winnerSide);
        if (winnerNode != null) {
            matchOrHeatRepository.findById(completed.getNextMatchId()).ifPresent(next -> {
                var nextP = (tools.jackson.databind.node.ObjectNode) next.getParticipantsJson().deepCopy();
                String slot = (completed.getPositionInRound() % 2 == 1) ? "red" : "blue";
                var adv = (tools.jackson.databind.node.ObjectNode) winnerNode.deepCopy();
                adv.put("score", 0);
                adv.put("warnings", 0);
                nextP.set(slot, adv);
                next.setParticipantsJson(nextP);
                if (!"TBD".equals(nextP.path("red").path("publicDisplayName").asString("TBD"))
                    && !"TBD".equals(nextP.path("blue").path("publicDisplayName").asString("TBD"))
                    && "PENDING".equals(next.getStatus())) {
                    next.setStatus("STAGED");
                }
                matchOrHeatRepository.save(next);
            });
        }
        String loserSide = "red".equals(winnerSide) ? "blue" : "red";
        var loserNode = p.get(loserSide);
        if (completed.getLoserNextMatchId() != null && loserNode != null) {
            matchOrHeatRepository.findById(completed.getLoserNextMatchId()).ifPresent(bronze -> {
                var bronzeP = (tools.jackson.databind.node.ObjectNode) bronze.getParticipantsJson().deepCopy();
                String slot = (completed.getPositionInRound() % 2 == 1) ? "red" : "blue";
                var adv = (tools.jackson.databind.node.ObjectNode) loserNode.deepCopy();
                adv.put("score", 0);
                adv.put("warnings", 0);
                bronzeP.set(slot, adv);
                bronze.setParticipantsJson(bronzeP);
                if (!"TBD".equals(bronzeP.path("red").path("publicDisplayName").asString("TBD"))
                    && !"TBD".equals(bronzeP.path("blue").path("publicDisplayName").asString("TBD"))
                    && "PENDING".equals(bronze.getStatus())) {
                    bronze.setStatus("STAGED");
                }
                matchOrHeatRepository.save(bronze);
            });
        }
    }

    @GetMapping(value = "/{tournamentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR', 'JUDGE')")
    public SseEmitter stream(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId,
        @RequestParam(value = "afterSeq", required = false) Long afterSeq
    ) {
        return sseService.subscribe(tournamentId, lastEventId != null ? lastEventId : afterSeq);
    }
}
