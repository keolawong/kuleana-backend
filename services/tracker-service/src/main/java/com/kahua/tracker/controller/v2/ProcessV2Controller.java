package com.kahua.tracker.controller.v2;

import com.kahua.tracker.dto.v2.CursorPageResponse;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.*;
import com.kahua.tracker.security.TrackerAccessService;
import com.kahua.tracker.security.TrackerPermission;
import com.kahua.tracker.service.v2.DashboardAndStreamService;
import com.kahua.tracker.service.v2.ProcessDefinitionService;
import com.kahua.tracker.service.v2.ProcessTransitionService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v2")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class ProcessV2Controller {

    private final ProcessTransitionService processTransitionService;
    private final ProcessDefinitionService processDefinitionService;
    private final DashboardAndStreamService dashboardAndStreamService;
    private final TrackerAccessService accessService;

    @GetMapping("/processes")
    public ResponseEntity<CursorPageResponse<ProcessSummaryResponse>> listProcesses(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String controlState,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String hop,
            @RequestParam(defaultValue = "false") boolean rootOnly,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processTransitionService.searchProcesses(
                orgId, rootOnly, status, controlState, owner, hop, from, to, q, cursor, limit));
    }

    @GetMapping("/processes/{id}")
    public ResponseEntity<ProcessSummaryResponse> getProcess(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processTransitionService.getProcess(orgId, id));
    }

    @GetMapping("/processes/{id}/children")
    public ResponseEntity<CursorPageResponse<ProcessSummaryResponse>> getChildren(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processTransitionService.getChildren(orgId, id, cursor, limit));
    }

    @PostMapping("/processes/{id}/children")
    public ResponseEntity<ProcessSummaryResponse> spawnChild(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            @Valid @RequestBody SpawnChildRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_WRITE);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        ProcessSummaryResponse created = processTransitionService.spawnProcess(
                orgId, request.processDefCode(), id, request.parentHopId(),
                request.externalId(), request.idempotencyKey(), request.ownerId(),
                request.metadata(), accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth)
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/processes/{id}/steps")
    public ResponseEntity<List<HopExecutionResponse>> getSteps(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processTransitionService.getSteps(orgId, id));
    }

    @PostMapping("/processes/{id}/transitions")
    public ResponseEntity<ProcessTransitionResponse> transition(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            @Valid @RequestBody ProcessTransitionRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_TRANSITION);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processTransitionService.transition(
                orgId, id, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @PostMapping("/processes/{id}/overrides")
    public ResponseEntity<ProcessTransitionResponse> requestOverride(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            @Valid @RequestBody ProcessOverrideRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_OVERRIDE_REQUEST);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(processTransitionService.requestOverride(
                orgId, id, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/definitions")
    public ResponseEntity<List<ProcessDefinitionResponse>> listDefinitions(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.DEFINITION_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processDefinitionService.listByOrg(orgId));
    }

    @GetMapping("/definitions/{id}")
    public ResponseEntity<ProcessDefinitionResponse> getDefinition(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.DEFINITION_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(processDefinitionService.getById(orgId, id));
    }

    @PostMapping("/definitions")
    public ResponseEntity<ProcessDefinitionResponse> publishDefinition(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody CreateProcessDefinitionRequest request,
            Authentication auth
    ) {
        if (Boolean.TRUE.equals(request.global())) {
            accessService.requireSuperAdmin(auth, "create global process definitions");
        } else {
            accessService.requirePermission(auth, TrackerPermission.DEFINITION_MANAGE);
        }
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED).body(processDefinitionService.createNewVersion(
                orgId, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/metrics/summary")
    public ResponseEntity<MetricsSummaryResponse> getMetricsSummary(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(dashboardAndStreamService.getMetricsSummary(orgId));
    }

    @GetMapping(value = "/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
            @RequestParam(required = false) String orgId,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.PROCESS_READ);
        String effectiveHeader = (orgIdHeader != null && !orgIdHeader.isBlank()) ? orgIdHeader : orgId;
        UUID resolvedOrgId = accessService.requireOrgId(effectiveHeader, auth);
        return dashboardAndStreamService.subscribe(resolvedOrgId, lastEventId);
    }
}
