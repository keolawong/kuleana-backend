package com.kahua.tournament.controller;

import com.kahua.tournament.service.DivisionAssignmentService;
import com.kahua.tournament.service.DivisionAssignmentService.AssignmentItemDto;
import com.kahua.tournament.service.DivisionAssignmentService.AssignmentListResponse;
import com.kahua.tournament.service.DivisionAssignmentService.AutoAssignResponse;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
public class DivisionAssignmentController {

    private final DivisionAssignmentService divisionAssignmentService;

    @PostMapping("/{tournamentId}/assignments/auto-assign")
    public ResponseEntity<AutoAssignResponse> autoAssign(
        @PathVariable UUID tournamentId,
        @RequestParam(defaultValue = "false") boolean resetOverrides,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(
            divisionAssignmentService.autoAssignTournament(orgId, tournamentId, resetOverrides, resolveActorId(auth))
        );
    }

    @GetMapping("/{tournamentId}/assignments")
    public ResponseEntity<AssignmentListResponse> listAssignments(
        @PathVariable UUID tournamentId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) UUID moduleId,
        @RequestParam(required = false) String q,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(
            divisionAssignmentService.listAssignments(orgId, tournamentId, status, moduleId, q)
        );
    }

    @PutMapping("/{tournamentId}/assignments/{assignmentId}")
    public ResponseEntity<AssignmentItemDto> overrideAssignment(
        @PathVariable UUID tournamentId,
        @PathVariable UUID assignmentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID divisionId = parseUuid(body != null ? body.get("divisionId") : null);
        String reason = body != null && body.get("reason") != null ? String.valueOf(body.get("reason")) : null;
        return ResponseEntity.ok(
            divisionAssignmentService.overrideAssignment(
                orgId, tournamentId, assignmentId, divisionId, reason, resolveActorId(auth)
            )
        );
    }

    private static UUID parseUuid(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : UUID.fromString(s);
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
