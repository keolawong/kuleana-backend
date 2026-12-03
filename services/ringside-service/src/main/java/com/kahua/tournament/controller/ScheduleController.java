package com.kahua.tournament.controller;

import com.kahua.tournament.service.ScheduleService;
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
public class ScheduleController {

    private final ScheduleService scheduleService;

    @PostMapping("/{tournamentId}/schedule")
    public ResponseEntity<List<Map<String, Object>>> generateSchedule(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(scheduleService.generateSchedule(orgId, tournamentId));
    }

    @PostMapping("/{tournamentId}/rings/{ringId}/reorder")
    public ResponseEntity<Void> reorderRingDivisions(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, List<UUID>> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        scheduleService.reorderRingDivisions(orgId, ringId, body.getOrDefault("divisionRunIds", List.of()));
        return ResponseEntity.noContent().build();
    }
}
