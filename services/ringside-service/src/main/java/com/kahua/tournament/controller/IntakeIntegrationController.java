package com.kahua.tournament.controller;

import com.kahua.tournament.entity.PendingRosterChange;
import com.kahua.tournament.entity.TournamentModule;
import com.kahua.tournament.service.IntakeIntegrationService;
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
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER')")
public class IntakeIntegrationController {

    private final IntakeIntegrationService intakeIntegrationService;

    @PostMapping("/{tournamentId}/sync-intake-events")
    public ResponseEntity<List<TournamentModule>> syncIntakeEvents(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(intakeIntegrationService.syncIntakeEvents(orgId, tournamentId));
    }

    @PostMapping("/{tournamentId}/sync-intake-registrations")
    public ResponseEntity<Map<String, Object>> syncIntakeRegistrations(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(intakeIntegrationService.syncIntakeRegistrations(orgId, tournamentId));
    }

    @GetMapping("/{tournamentId}/unmatched-competitors")
    public ResponseEntity<List<PendingRosterChange>> getUnmatchedCompetitors(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(intakeIntegrationService.getUnmatchedCompetitors(orgId, tournamentId));
    }

    @PostMapping("/pending-roster-changes/{id}/resolve")
    public ResponseEntity<PendingRosterChange> resolvePendingRosterChange(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID actorId = resolveActorId(auth);
        UUID targetRunId = body != null && body.get("targetDivisionRunId") != null
            ? UUID.fromString(String.valueOf(body.get("targetDivisionRunId"))) : null;
        UUID targetDivId = body != null && body.get("targetDivisionId") != null
            ? UUID.fromString(String.valueOf(body.get("targetDivisionId"))) : null;
        String action = body != null && body.get("action") != null ? String.valueOf(body.get("action")) : "RESOLVE";
        String notes = body != null && body.get("resolutionNotes") != null ? String.valueOf(body.get("resolutionNotes")) : null;
        return ResponseEntity.ok(intakeIntegrationService.resolvePendingRosterChange(
            orgId, id, actorId, targetRunId, targetDivId, action, notes));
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
