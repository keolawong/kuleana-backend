package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.BracketService;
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
    private final BracketService bracketService;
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

        bracketService.ensureMatchesForDivisionRun(orgId, div.getId());

        return ResponseEntity.ok(div);
    }

    private List<MatchOrHeat> ensureFullBracket(UUID orgId, DivisionRun div, List<CompetitorEntry> comps) {
        return bracketService.ensureMatchesForDivisionRun(orgId, div.getId());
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
