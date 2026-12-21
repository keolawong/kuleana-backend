package com.kahua.tracker.controller.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.*;
import com.kahua.tracker.dto.v2.CursorPageResponse;
import com.kahua.tracker.security.TrackerAccessService;
import com.kahua.tracker.security.TrackerPermission;
import com.kahua.tracker.service.v2.AuditLedgerService;
import com.kahua.tracker.service.v2.ControlAndApprovalService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v2")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class AuditAndControlV2Controller {

    private final AuditLedgerService auditLedgerService;
    private final ControlAndApprovalService controlAndApprovalService;
    private final TrackerAccessService accessService;

    @GetMapping("/audit/events")
    public ResponseEntity<CursorPageResponse<AuditEventResponse>> listAuditEvents(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) UUID processId,
            @RequestParam(required = false) UUID rootProcessId,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.AUDIT_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        auditLedgerService.recordEvent(
                orgId, accessService.getActorId(auth), "USER", accessService.resolveCanonicalRoleNames(auth),
                "AUDIT_READ", "audit_event", processId != null ? processId.toString() : "org:" + orgId,
                processId, rootProcessId, null, null, null, null, "AUDIT_READ", null, "ALLOWED", null, null
        );
        return ResponseEntity.ok(auditLedgerService.searchEvents(
                orgId, processId, rootProcessId, actor, action, cursor, limit));
    }

    @GetMapping("/audit/verify")
    public ResponseEntity<AuditVerifyResponse> verifyAuditChain(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.AUDIT_VERIFY);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        AuditVerifyResponse result = auditLedgerService.verifyChain(orgId, from, to);
        auditLedgerService.recordEvent(
                orgId, accessService.getActorId(auth), "USER", accessService.resolveCanonicalRoleNames(auth),
                "AUDIT_VERIFY", "audit_event", "org:" + orgId,
                null, null, null, null, null, null,
                result.intact() ? "CHAIN_INTACT" : "CHAIN_BROKEN", null,
                result.intact() ? "ALLOWED" : "BREACH", null, null
        );
        return ResponseEntity.ok(result);
    }

    @PostMapping("/audit/exports")
    public ResponseEntity<AuditExportResponse> exportAudit(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestBody AuditExportRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.AUDIT_EXPORT);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(auditLedgerService.exportEvents(
                orgId, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/approvals")
    public ResponseEntity<CursorPageResponse<ApprovalRequestResponse>> listApprovals(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(controlAndApprovalService.listApprovals(orgId, status, cursor, limit));
    }

    @PostMapping("/approvals/{id}/decision")
    public ResponseEntity<ApprovalRequestResponse> decideApproval(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            @Valid @RequestBody ApprovalDecisionRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.APPROVAL_DECIDE);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(controlAndApprovalService.decide(
                orgId, id, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/controls/findings")
    public ResponseEntity<CursorPageResponse<ControlFindingResponse>> listFindings(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(controlAndApprovalService.listFindings(orgId, status, severity, cursor, limit));
    }

    @GetMapping("/controls/definitions")
    public ResponseEntity<java.util.List<ControlDefinitionResponse>> listControlDefinitions(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(controlAndApprovalService.listControlDefinitions(orgId));
    }

    @PostMapping("/controls/definitions")
    public ResponseEntity<ControlDefinitionResponse> createControlDefinition(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody CreateControlDefinitionRequest request,
            Authentication auth
    ) {
        if (Boolean.TRUE.equals(request.global())) {
            accessService.requireSuperAdmin(auth, "create global control definitions");
        } else {
            accessService.requirePermission(auth, TrackerPermission.CONTROL_MANAGE);
        }
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
                .body(controlAndApprovalService.createControlDefinition(
                        orgId, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/processes/{id}/controls")
    public ResponseEntity<java.util.List<ControlEvaluationResponse>> listProcessControls(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @PathVariable UUID id,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(controlAndApprovalService.listProcessControlEvaluations(orgId, id));
    }
}
