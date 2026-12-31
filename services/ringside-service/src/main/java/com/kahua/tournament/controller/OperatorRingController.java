package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.BracketService;
import com.kahua.tournament.service.EffectiveRulesResolver;
import com.kahua.tournament.service.ScoreMutationService;
import com.kahua.tournament.service.TournamentSseService;
import com.kahua.tournament.service.TrackerEventClient;
import com.kahua.tournament.security.TournamentTenantUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
public class OperatorRingController {

    private final TournamentRepository tournamentRepository;
    private final RingRepository ringRepository;
    private final DivisionRepository divisionRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final EventConfigRepository eventConfigRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;
    private final ScoreEventRepository scoreEventRepository;
    private final BracketService bracketService;
    private final EffectiveRulesResolver effectiveRulesResolver;
    private final ScoreMutationService scoreMutationService;
    private final TournamentSseService sseService;
    private final TrackerEventClient trackerEventClient;
    private final ObjectMapper objectMapper;

    @GetMapping("/{tournamentId}/rings/{ringId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR', 'JUDGE')")
    public ResponseEntity<?> getRingState(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId).orElse(null);
        Ring ring = ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));

        List<DivisionRun> queue = divisionRunRepository.findByRingIdOrderBySequenceOrderAsc(ringId);
        DivisionRun activeDiv = ring.getActiveDivisionRunId() != null
            ? queue.stream().filter(d -> d.getId().equals(ring.getActiveDivisionRunId())).findFirst().orElse(null)
            : null;
        Division division = (activeDiv != null && activeDiv.getDivisionId() != null)
            ? divisionRepository.findByIdAndOrgId(activeDiv.getDivisionId(), orgId).orElse(null)
            : null;
        EventConfig config = (activeDiv != null && activeDiv.getEventConfigId() != null)
            ? eventConfigRepository.findById(activeDiv.getEventConfigId()).orElse(null)
            : null;
        JsonNode effectiveRules = activeDiv != null
            ? effectiveRulesResolver.resolveJsonForDivisionRun(config, division, activeDiv)
            : null;
        List<CompetitorEntry> competitors = activeDiv != null
            ? competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(activeDiv.getId())
            : List.of();
        List<MatchOrHeat> matches = activeDiv != null
            ? ensureFullBracket(orgId, activeDiv, competitors)
            : List.of();

        Map<String, Object> tournamentMeta = new LinkedHashMap<>();
        if (tournament != null) {
            tournamentMeta.put("id", tournament.getId());
            tournamentMeta.put("name", tournament.getName());
            tournamentMeta.put("status", tournament.getStatus());
            if (tournament.getSettingsJson() != null) {
                if (tournament.getSettingsJson().has("terminology")) {
                    tournamentMeta.put("terminology", tournament.getSettingsJson().get("terminology"));
                }
                if (tournament.getSettingsJson().has("broadcastBanner")) {
                    tournamentMeta.put("broadcastBanner", tournament.getSettingsJson().get("broadcastBanner").asString(null));
                }
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tournament", tournamentMeta);
        payload.put("ring", ring);
        payload.put("divisionQueue", queue);
        payload.put("activeDivision", activeDiv != null ? activeDiv : Map.of());
        payload.put("eventConfig", config != null ? config : Map.of());
        payload.put("effectiveRules", effectiveRules != null ? effectiveRules : Map.of());
        payload.put("lockedRules", activeDiv != null && activeDiv.getLockedRulesJson() != null ? activeDiv.getLockedRulesJson() : (effectiveRules != null ? effectiveRules : Map.of()));
        payload.put("declarationsLocked", activeDiv != null && activeDiv.isDeclarationsLocked());
        payload.put("declarationsLockedAtUtc", activeDiv != null ? activeDiv.getDeclarationsLockedAtUtc() : null);
        payload.put("competitors", competitors);
        payload.put("matches", matches);

        return ResponseEntity.ok(payload);
    }

    @PostMapping("/{tournamentId}/events/batch")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR', 'JUDGE')")
    public ResponseEntity<?> submitEvents(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @Valid @RequestBody BatchScoreEventRequest request,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        try {
            BatchScoreEventResponse response = scoreMutationService.processBatch(orgId, tournamentId, null, request);
            return ResponseEntity.ok(response);
        } catch (ScoreMutationService.StateConflictException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(conflict.getConflict());
        }
    }

    @GetMapping("/{tournamentId}/matches/{matchId}/events")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR', 'JUDGE')")
    public ResponseEntity<List<ScoreEvent>> getMatchEvents(
        @PathVariable UUID tournamentId,
        @PathVariable UUID matchId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        matchOrHeatRepository.findByIdAndOrgId(matchId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Match not found"));
        return ResponseEntity.ok(scoreEventRepository.findByMatchIdOrderBySeqNoAsc(matchId));
    }

    /**
     * FR-6.5: Load a staged match onto the ring console, enforcing the Strict In-Progress Switch Lock.
     */
    @PostMapping("/{tournamentId}/rings/{ringId}/load-match/{matchId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<?> loadMatchOntoRing(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId,
        @PathVariable UUID matchId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        MatchOrHeat match = matchOrHeatRepository.findByIdAndOrgId(matchId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Match not found"));
        try {
            scoreMutationService.assertNoOtherLiveMatchInDivision(match.getDivisionRunId(), match.getId());
        } catch (ScoreMutationService.StateConflictException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(conflict.getConflict());
        }
        if ("PENDING".equalsIgnoreCase(match.getStatus())) {
            match.setStatus("STAGED");
            match.setUpdatedAtUtc(Instant.now());
            match = matchOrHeatRepository.save(match);
        }
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(match.getDivisionRunId(), orgId).orElse(null);
        UUID divId = divRun != null && divRun.getDivisionId() != null ? divRun.getDivisionId() : match.getDivisionRunId();
        boolean isBracket = divRun == null || TrackerEventClient.isBracketRun(divRun.getBracketType());
        trackerEventClient.emitMatchHop(
            orgId, divId, match.getDivisionRunId(), isBracket, match.getId(),
            "LOADED_ON_RING", "ADVANCE", match.getStatus(),
            auth != null ? auth.getName() : null, "USER", List.of("OPERATOR"),
            "MATCH_LOADED_ON_RING", "Match loaded onto ring",
            "load:" + ringId + ":" + match.getUpdatedAtUtc().toEpochMilli(),
            null, Map.of("matchId", match.getId().toString(), "ringId", ringId.toString(), "status", match.getStatus())
        );
        return ResponseEntity.ok(match);
    }

    /**
     * FR-6.2 / FR-6.5: Load a competitor onto the ring for ONE_AT_A_TIME runs, enforcing the Strict In-Progress Switch Lock.
     */
    @PostMapping("/{tournamentId}/rings/{ringId}/load-competitor/{competitorId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<?> loadCompetitorOntoRing(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId,
        @PathVariable UUID competitorId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        CompetitorEntry entry = competitorEntryRepository.findByIdAndOrgId(competitorId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Competitor not found"));
        try {
            scoreMutationService.assertNoOtherLiveMatchInDivision(entry.getDivisionRunId(), null);
        } catch (ScoreMutationService.StateConflictException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(conflict.getConflict());
        }
        entry.setStatus("UP_NOW");
        return ResponseEntity.ok(competitorEntryRepository.save(entry));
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
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        CompetitorEntry entry = competitorEntryRepository.findByIdAndOrgId(competitorId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Competitor not found"));
        String previousStatus = entry.getStatus();
        String newStatus = body.getOrDefault("status", entry.getStatus());
        entry.setStatus(newStatus);
        CompetitorEntry saved = competitorEntryRepository.save(entry);
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(saved.getDivisionRunId(), orgId).orElse(null);
        UUID divId = divRun != null && divRun.getDivisionId() != null ? divRun.getDivisionId() : saved.getDivisionRunId();
        UUID divTournamentId = divRun != null && divRun.getTournamentId() != null ? divRun.getTournamentId() : tournamentId;
        trackerEventClient.emitDivisionHop(
            orgId, divTournamentId, divId, "COMPETITOR_STATUS_OVERRIDDEN", "ADVANCE", divRun != null ? divRun.getStatus() : null,
            auth != null ? auth.getName() : null, "USER", List.of("OPERATOR"),
            "COMPETITOR_STATUS_OVERRIDE", "Competitor status overridden",
            "comp:" + saved.getId() + ":" + newStatus,
            previousStatus != null ? Map.of("status", previousStatus) : null,
            Map.of("competitorId", saved.getId().toString(), "status", newStatus, "divisionRunId", saved.getDivisionRunId().toString())
        );
        return ResponseEntity.ok(saved);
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
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Ring ring = ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        DivisionRun div = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        Division division = div.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(div.getDivisionId(), orgId).orElse(null)
            : null;
        EventConfig cfg = div.getEventConfigId() != null
            ? eventConfigRepository.findById(div.getEventConfigId()).orElse(null)
            : null;

        if (div.getRulesLockedAtUtc() == null) {
            JsonNode resolvedEffectiveRules = effectiveRulesResolver.computeUnlockedEffectiveJson(cfg, division, div);
            div.setLockedRulesJson(resolvedEffectiveRules);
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

        UUID divId = div.getDivisionId() != null ? div.getDivisionId() : div.getId();
        UUID divTournamentId = div.getTournamentId() != null ? div.getTournamentId() : tournamentId;
        trackerEventClient.emitDivisionHop(
            orgId, divTournamentId, divId, "STARTED_RULES_LOCKED", "ADVANCE", div.getStatus(),
            auth != null ? auth.getName() : null, "USER", List.of("OPERATOR"),
            "DIVISION_STARTED", "Division started and rules locked",
            "start:" + div.getId() + ":" + (div.getRulesLockedAtUtc() != null ? div.getRulesLockedAtUtc().toEpochMilli() : div.getUpdatedAtUtc().toEpochMilli()),
            null, Map.of("divisionRunId", div.getId().toString(), "ringId", ring.getId().toString(), "rulesLocked", true, "status", div.getStatus())
        );

        return ResponseEntity.ok(div);
    }

    private List<MatchOrHeat> ensureFullBracket(UUID orgId, DivisionRun div, List<CompetitorEntry> comps) {
        return bracketService.ensureMatchesForDivisionRun(orgId, div.getId());
    }

    /**
     * Save pre-break declaredCounts for active competitors in an ATTEMPT_RATIO division.
     * Optionally locks immediately when body.lock == true.
     */
    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/declarations")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<Map<String, Object>> saveDeclarations(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> declarations = body != null && body.get("declarations") instanceof List<?> list
            ? (List<Map<String, Object>>) list
            : List.of();
        boolean lock = body != null && Boolean.TRUE.equals(body.get("lock"));
        return ResponseEntity.ok(
            bracketService.saveAttemptDeclarations(orgId, tournamentId, divisionRunId, declarations, lock)
        );
    }

    /**
     * Lock pre-break declarations once all active competitors have declaredCount > 0.
     */
    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/declarations/lock")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<Map<String, Object>> lockDeclarations(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        return ResponseEntity.ok(
            bracketService.lockAttemptDeclarations(orgId, tournamentId, divisionRunId)
        );
    }

    /**
     * Unlock pre-break declarations. Allowed for operators only before any boards are broken;
     * requires ADMIN role + reasonCode once breaking has started.
     */
    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/declarations/unlock")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
    public ResponseEntity<Map<String, Object>> unlockDeclarations(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        String reasonCode = body != null && body.get("reasonCode") != null ? String.valueOf(body.get("reasonCode")) : null;
        boolean isAdmin = auth != null && auth.getAuthorities().stream().anyMatch(a -> {
            String r = a.getAuthority();
            return "ROLE_ADMIN".equals(r) || "ROLE_SUPERADMIN".equals(r) || "ROLE_SUPER_ADMIN".equals(r) || "ROLE_OWNER".equals(r);
        });
        return ResponseEntity.ok(
            bracketService.unlockAttemptDeclarations(orgId, tournamentId, divisionRunId, reasonCode, isAdmin)
        );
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
