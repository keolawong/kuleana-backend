package com.kahua.tournament.controller;

import com.kahua.tournament.entity.BracketResult;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.service.BracketResultService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
public class BracketResultController {

    private final BracketResultService bracketResultService;

    @PostMapping("/results")
    public ResponseEntity<BracketResult> recordResult(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID divisionRunId = UUID.fromString(String.valueOf(body.get("divisionRunId")));
        UUID personId = UUID.fromString(String.valueOf(body.get("personId")));
        int placement = ((Number) body.get("placement")).intValue();
        return ResponseEntity.ok(bracketResultService.recordResult(orgId, divisionRunId, personId, placement));
    }

    @PostMapping("/results/batch/{divisionRunId}")
    public ResponseEntity<List<BracketResult>> recordBatchResults(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody List<Map<String, Object>> items,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketResultService.recordBatchResults(orgId, divisionRunId, items));
    }

    @GetMapping("/brackets/{divisionRunId}/results")
    public ResponseEntity<List<BracketResult>> getBracketResults(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketResultService.getResultsForBracket(orgId, divisionRunId));
    }

    @GetMapping("/brackets/{divisionRunId}/results/podium")
    public ResponseEntity<Map<String, Object>> getBracketPodium(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketResultService.getPodiumForBracket(orgId, divisionRunId));
    }

    @GetMapping("/{tournamentId}/results")
    public ResponseEntity<List<BracketResult>> getTournamentResults(
        @PathVariable UUID tournamentId,
        @RequestParam(defaultValue = "false") boolean includeExhibition,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketResultService.getResultsForTournament(orgId, tournamentId, includeExhibition));
    }

    @PostMapping("/brackets/{divisionRunId}/results/finalize")
    public ResponseEntity<DivisionRun> finalizeBracket(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketResultService.finalizeBracket(orgId, divisionRunId));
    }

    @PostMapping("/{tournamentId}/results/auto-finalize-uncontested")
    public ResponseEntity<List<DivisionRun>> autoFinalizeUncontested(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(bracketResultService.autoFinalizeUncontested(orgId, tournamentId));
    }

    @DeleteMapping("/results/{resultId}")
    public ResponseEntity<Void> deleteResult(
        @PathVariable UUID resultId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        bracketResultService.deleteResult(orgId, resultId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/brackets/{divisionRunId}/results")
    public ResponseEntity<Void> clearBracketResults(
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        bracketResultService.clearBracketResults(orgId, divisionRunId);
        return ResponseEntity.noContent().build();
    }
}
