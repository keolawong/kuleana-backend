package com.kahua.tournament.controller;

import com.kahua.tournament.entity.BracketResult;
import com.kahua.tournament.entity.CompetitorEntry;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.entity.MatchOrHeat;
import com.kahua.tournament.repository.CompetitorEntryRepository;
import com.kahua.tournament.repository.DivisionRunRepository;
import com.kahua.tournament.repository.MatchOrHeatRepository;
import com.kahua.tournament.service.BracketQueryService;
import com.kahua.tournament.service.BracketResultService;
import com.kahua.tournament.service.BracketService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
public class BracketController {

    private final BracketService bracketService;
    private final BracketQueryService bracketQueryService;
    private final BracketResultService bracketResultService;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;

    @GetMapping("/{tournamentId}/brackets")
    public ResponseEntity<?> listBrackets(
        @PathVariable UUID tournamentId,
        @RequestParam(value = "page", required = false) Integer page,
        @RequestParam(value = "size", required = false) Integer size,
        @RequestParam(value = "q", required = false) String q,
        @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        if (page != null || size != null) {
            int p = Math.max(0, page != null ? page : 0);
            int s = Math.min(200, Math.max(1, size != null ? size : 50));
            var res = bracketQueryService.listBracketsPage(tournamentId, orgId, q, p, s);
            if (ifNoneMatch != null && ifNoneMatch.equals(res.etag())) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(res.etag()).build();
            }
            return ResponseEntity.ok().eTag(res.etag()).body(res.payload());
        }
        var res = bracketQueryService.listBracketsAll(tournamentId, orgId);
        if (ifNoneMatch != null && ifNoneMatch.equals(res.etag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(res.etag()).build();
        }
        return ResponseEntity.ok().eTag(res.etag()).body(res.payload());
    }

    @GetMapping("/brackets/{divisionRunId}")
    public ResponseEntity<Map<String, Object>> getBracketDetail(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));
        return ResponseEntity.ok(bracketService.buildRichDivisionPayload(orgId, bracket, false));
    }

    @PostMapping("/brackets/{divisionRunId}/matches/{matchId}/advance")
    public ResponseEntity<Map<String, Object>> advanceMatch(
        @PathVariable UUID divisionRunId,
        @PathVariable UUID matchId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID winnerPersonId = body.get("winnerPersonId") != null && !String.valueOf(body.get("winnerPersonId")).isBlank()
            ? UUID.fromString(String.valueOf(body.get("winnerPersonId")))
            : null;
        boolean isDq = Boolean.TRUE.equals(body.get("isDq"));
        boolean isMedicalForfeit = Boolean.TRUE.equals(body.get("isMedicalForfeit"));
        return ResponseEntity.ok(
            bracketService.advanceMatch(orgId, divisionRunId, matchId, winnerPersonId, isDq, isMedicalForfeit)
        );
    }

    @GetMapping({
        "/brackets/{divisionRunId}/standings",
        "/{tournamentId}/divisions/{divisionRunId}/standings"
    })
    public ResponseEntity<Map<String, Object>> getGroupStandings(
        @PathVariable(required = false) UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketService.computeGroupStandings(orgId, divisionRunId, false));
    }

    @PostMapping("/brackets/{divisionRunId}/advance-top-k")
    public ResponseEntity<DivisionRun> advanceGroupTopK(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Integer topK = body != null && body.get("topK") instanceof Number n ? n.intValue() : null;
        String targetBracketType = body != null ? (String) body.get("bracketType") : null;
        return ResponseEntity.ok(bracketService.advanceGroupTopKToBracket(orgId, divisionRunId, topK, targetBracketType));
    }

    @PutMapping("/brackets/{divisionRunId}")
    public ResponseEntity<DivisionRun> updateBracket(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));
        if (body.containsKey("name")) bracket.setName((String) body.get("name"));
        if (body.containsKey("displayName")) bracket.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("isExhibition")) bracket.setExhibition(Boolean.TRUE.equals(body.get("isExhibition")));
        if (body.containsKey("isActive")) bracket.setActive(Boolean.TRUE.equals(body.get("isActive")));
        if (body.containsKey("status")) bracket.setStatus((String) body.get("status"));
        bracket.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(divisionRunRepository.save(bracket));
    }

    @PostMapping("/{tournamentId}/brackets/generate/tournament")
    public ResponseEntity<List<DivisionRun>> generateForTournament(
        @PathVariable UUID tournamentId,
        @RequestParam(defaultValue = "false") boolean recreate,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketService.generateForTournament(orgId, tournamentId, recreate));
    }

    @PostMapping("/modules/{moduleId}/brackets/generate")
    public ResponseEntity<List<DivisionRun>> generateForModule(
        @PathVariable UUID moduleId,
        @RequestParam(defaultValue = "false") boolean recreate,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketService.generateForModule(orgId, moduleId, recreate));
    }

    @PostMapping("/divisions/{divisionId}/brackets/generate")
    public ResponseEntity<DivisionRun> generateForDivision(
        @PathVariable UUID divisionId,
        @RequestParam(defaultValue = "false") boolean recreate,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketService.generateForDivision(orgId, divisionId, recreate));
    }

    @PostMapping("/brackets/combine")
    public ResponseEntity<DivisionRun> combineDivisions(
        @RequestParam(defaultValue = "false") boolean recreate,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        @SuppressWarnings("unchecked")
        List<String> rawIds = (List<String>) body.getOrDefault("divisionIds", List.of());
        List<UUID> divisionIds = rawIds.stream().map(UUID::fromString).toList();
        return ResponseEntity.ok(bracketService.combineDivisions(orgId, divisionIds, recreate));
    }

    @PostMapping("/{tournamentId}/brackets/custom")
    public ResponseEntity<DivisionRun> createCustomBracket(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID moduleId = body.get("moduleId") != null && !String.valueOf(body.get("moduleId")).isBlank()
            ? UUID.fromString(String.valueOf(body.get("moduleId")))
            : null;
        @SuppressWarnings("unchecked")
        List<String> rawCompetitorIds = (List<String>) body.getOrDefault("competitorIds", List.of());
        List<UUID> competitorIds = rawCompetitorIds.stream().map(UUID::fromString).toList();
        String bracketType = (String) body.get("bracketType");
        boolean isExhibition = Boolean.TRUE.equals(body.get("isExhibition"));
        String name = (String) body.get("name");
        return ResponseEntity.ok(
            bracketService.createCustomBracket(orgId, tournamentId, moduleId, competitorIds, bracketType, isExhibition, name)
        );
    }

    @PostMapping("/brackets/{divisionRunId}/split")
    public ResponseEntity<List<DivisionRun>> splitBracket(
        @PathVariable UUID divisionRunId,
        @RequestParam(defaultValue = "2") int pools,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        List<List<UUID>> customPools = null;
        if (body != null && body.get("customPools") instanceof List<?> rawPools) {
            customPools = rawPools.stream()
                .map(p -> ((List<?>) p).stream().map(id -> UUID.fromString(String.valueOf(id))).toList())
                .toList();
        }
        return ResponseEntity.ok(bracketService.splitBracketIntoPools(orgId, divisionRunId, pools, customPools));
    }

    @PostMapping("/brackets/{divisionRunId}/reseed")
    public ResponseEntity<DivisionRun> reseedBracket(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        @SuppressWarnings("unchecked")
        List<String> rawIds = (List<String>) body.getOrDefault("competitorIds", List.of());
        List<UUID> orderedIds = rawIds.stream().map(UUID::fromString).toList();
        return ResponseEntity.ok(bracketService.reseedBracket(orgId, divisionRunId, orderedIds));
    }

    @PostMapping("/brackets/{runId}/swap-slots")
    public ResponseEntity<Map<String, Object>> swapRound1Slots(
        @PathVariable UUID runId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID actorId = resolveActorId(auth);
        UUID match1Id = UUID.fromString(String.valueOf(body.get("match1Id")));
        UUID match2Id = UUID.fromString(String.valueOf(body.get("match2Id")));
        int side1 = ((Number) body.get("side1")).intValue();
        int side2 = ((Number) body.get("side2")).intValue();
        return ResponseEntity.ok(bracketService.swapRound1Slots(orgId, runId, match1Id, side1, match2Id, side2, actorId));
    }

    @PostMapping("/brackets/{runId}/reassign-competitor")
    public ResponseEntity<Map<String, Object>> reassignCompetitor(
        @PathVariable UUID runId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID actorId = resolveActorId(auth);
        UUID personId = UUID.fromString(String.valueOf(body.get("personId")));
        UUID targetRunId = UUID.fromString(String.valueOf(body.get("targetDivisionRunId")));
        return ResponseEntity.ok(bracketService.reassignCompetitor(orgId, runId, personId, targetRunId, actorId));
    }

    @GetMapping("/brackets/{runId}/audit-log")
    public ResponseEntity<?> getAuditLog(
        @PathVariable UUID runId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketService.getAuditLog(orgId, runId));
    }

    @PostMapping("/brackets/{runId}/acknowledge-reseed")
    public ResponseEntity<DivisionRun> acknowledgeReseed(
        @PathVariable UUID runId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketService.acknowledgeReseedNotice(orgId, runId));
    }

    private static UUID resolveActorId(Authentication auth) {
        if (auth == null || auth.getName() == null) return null;
        try {
            return UUID.fromString(auth.getName());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
