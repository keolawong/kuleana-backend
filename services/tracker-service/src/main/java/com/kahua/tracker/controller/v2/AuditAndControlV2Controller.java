package com.kahua.tracker.controller.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.*;
import com.kahua.tracker.dto.v2.CursorPageResponse;
import com.kahua.tracker.security.TrackerAccessService;
import com.kahua.tracker.security.TrackerPermission;
import com.kahua.tracker.service.v2.AuditLedgerService;
import com.kahua.tracker.service.v2.ControlAndApprovalService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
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
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.AUDITOR)
    public ResponseEntity<CursorPageResponse<AuditEventResponse>> listAuditEvents(
            @RequestParam(required = false) UUID processId,
            @RequestParam(required = false) UUID rootProcessId,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.AUDIT_READ);
        UUID orgId = accessService.requireOrgId();
        auditLedgerService.recordEvent(
                orgId, accessService.getActorId(auth), "USER", accessService.resolveCanonicalRoleNames(auth),
                "AUDIT_READ", "audit_event", processId != null ? processId.toString() : "org:" + orgId,
                processId, rootProcessId, null, null, null, null, "AUDIT_READ", null, "ALLOWED", null, null
        );
        return ResponseEntity.ok(auditLedgerService.searchEvents(
                orgId, processId, rootProcessId, actor, action, cursor, limit));
    }

    @GetMapping("/audit/verify")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.AUDITOR)
    public ResponseEntity<AuditVerifyResponse> verifyAuditChain(
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.AUDIT_VERIFY);
        UUID orgId = accessService.requireOrgId();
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
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.AUDITOR)
    public ResponseEntity<AuditExportResponse> exportAudit(
            @RequestBody AuditExportRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.AUDIT_EXPORT);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.ok(auditLedgerService.exportEvents(
                orgId, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/approvals")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.VIEWER)
    public ResponseEntity<CursorPageResponse<ApprovalRequestResponse>> listApprovals(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.ok(controlAndApprovalService.listApprovals(orgId, status, cursor, limit));
    }

    @PostMapping("/approvals/{id}/decision")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.APPROVER)
    public ResponseEntity<ApprovalRequestResponse> decideApproval(
            @PathVariable UUID id,
            @Valid @RequestBody ApprovalDecisionRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.APPROVAL_DECIDE);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.ok(controlAndApprovalService.decide(
                orgId, id, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/controls/findings")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.VIEWER)
    public ResponseEntity<CursorPageResponse<ControlFindingResponse>> listFindings(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.ok(controlAndApprovalService.listFindings(orgId, status, severity, cursor, limit));
    }

    @GetMapping("/controls/definitions")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.VIEWER)
    public ResponseEntity<List<ControlDefinitionResponse>> listControlDefinitions(
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.ok(controlAndApprovalService.listControlDefinitions(orgId));
    }

    @PostMapping("/controls/definitions")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.MANAGER)
    public ResponseEntity<ControlDefinitionResponse> createControlDefinition(
            @Valid @RequestBody CreateControlDefinitionRequest request,
            Authentication auth
    ) {
        if (Boolean.TRUE.equals(request.global())) {
            accessService.requireSuperAdmin(auth, "create global control definitions");
        } else {
            accessService.requirePermission(auth, TrackerPermission.CONTROL_MANAGE);
        }
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(controlAndApprovalService.createControlDefinition(
                        orgId, accessService.getActorId(auth), accessService.resolveCanonicalRoleNames(auth), request));
    }

    @GetMapping("/processes/{id}/controls")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.VIEWER)
    public ResponseEntity<List<ControlEvaluationResponse>> listProcessControls(
            @PathVariable UUID id,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.CONTROL_READ);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.ok(controlAndApprovalService.listProcessControlEvaluations(orgId, id));
    }
}
