package com.kahua.tournament.controller;

import com.kahua.tournament.entity.BracketResult;
import com.kahua.tournament.entity.CompetitorEntry;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.entity.MatchOrHeat;
import com.kahua.tournament.repository.CompetitorEntryRepository;
import com.kahua.tournament.repository.DivisionRunRepository;
import com.kahua.tournament.repository.MatchOrHeatRepository;
import com.kahua.tournament.service.BracketResultService;
import com.kahua.tournament.service.BracketService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Map<UUID, Long> compCounts = new java.util.HashMap<>();
        for (Object[] row : competitorEntryRepository.countByDivisionRunIdForOrg(orgId)) {
            compCounts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        Map<UUID, Long> matchCounts = new java.util.HashMap<>();
        for (Object[] row : matchOrHeatRepository.countByDivisionRunIdForOrg(orgId)) {
            matchCounts.put((UUID) row[0], ((Number) row[1]).longValue());
        }

        if (page != null || size != null) {
            int p = Math.max(0, page != null ? page : 0);
            int s = Math.min(200, Math.max(1, size != null ? size : 50));
            String trimmedQ = q == null ? "" : q.trim();
            Page<DivisionRun> runPage = divisionRunRepository.searchActiveBrackets(tournamentId, orgId, trimmedQ, PageRequest.of(p, s));
            List<Map<String, Object>> items = runPage.getContent().stream().map(run -> Map.<String, Object>of(
                "bracket", run,
                "competitorCount", compCounts.getOrDefault(run.getId(), 0L),
                "matchCount", matchCounts.getOrDefault(run.getId(), 0L)
            )).toList();
            return ResponseEntity.ok(Map.of(
                "items", items,
                "page", runPage.getNumber(),
                "size", runPage.getSize(),
                "totalElements", runPage.getTotalElements(),
                "totalPages", runPage.getTotalPages()
            ));
        }

        List<DivisionRun> runs = divisionRunRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId);
        List<Map<String, Object>> payload = runs.stream().map(run -> Map.<String, Object>of(
            "bracket", run,
            "competitorCount", compCounts.getOrDefault(run.getId(), 0L),
            "matchCount", matchCounts.getOrDefault(run.getId(), 0L)
        )).toList();
        return ResponseEntity.ok(payload);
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
        List<CompetitorEntry> competitors = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId);
        List<BracketResult> results = bracketResultService.getResultsForBracket(orgId, divisionRunId);
        return ResponseEntity.ok(Map.of(
            "bracket", bracket,
            "competitors", competitors,
            "matches", matches,
            "results", results
        ));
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
}
