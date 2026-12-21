package com.kahua.tracker.service.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.ApprovalDecisionRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.ApprovalRequestResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.ControlDefinitionResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.ControlEvaluationResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.ControlFindingResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.CreateControlDefinitionRequest;
import com.kahua.tracker.dto.v2.CursorPageResponse;
import com.kahua.tracker.entity.v2.*;
import com.kahua.tracker.repository.v2.*;
import com.kahua.tracker.util.CanonicalJson;
import com.kahua.tracker.util.KeysetCursor;
import com.kahua.tracker.util.UuidV7;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class ControlAndApprovalService {

    private final ApprovalRequestRepository approvalRequestRepository;
    private final ApprovalDecisionRepository approvalDecisionRepository;
    private final ControlDefinitionRepository controlDefinitionRepository;
    private final ControlEvaluationRepository controlEvaluationRepository;
    private final ControlFindingRepository controlFindingRepository;
    private final ProcessInstanceRepository processInstanceRepository;
    private final ProcessHopRepository processHopRepository;
    private final AuditLedgerService auditLedgerService;

    @Transactional
    public ApprovalRequest createApprovalRequest(
            UUID orgId,
            UUID processId,
            UUID hopId,
            UUID controlEvalId,
            String requestedBy,
            int requiredApprovals,
            String canonicalPayloadJson,
            String reasonCode,
            String reasonText,
            int expiresInHours
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        byte[] payloadHash = CanonicalJson.sha256Bytes(canonicalPayloadJson);

        ApprovalRequest request = ApprovalRequest.builder()
                .id(UuidV7.generate())
                .orgId(orgId)
                .processId(processId)
                .hopId(hopId)
                .controlEvalId(controlEvalId)
                .requestedBy(requestedBy)
                .requiredApprovals(Math.max(1, requiredApprovals))
                .payloadHash(payloadHash)
                .status("PENDING")
                .reasonCode(reasonCode)
                .reasonText(reasonText)
                .expiresAt(now.plusHours(Math.max(1, expiresInHours)))
                .createdAt(now)
                .build();

        return approvalRequestRepository.save(request);
    }

    /**
     * Records a four-eyes approval/rejection decision enforcing:
     * 1. Expiry check
     * 2. Payload SHA-256 hash match (prevents swap-after-approval)
     * 3. Segregation of Duties: approver != requester AND approver not a previous actor on this process
     * 4. No duplicate decision by the same approver
     */
    @Transactional
    public ApprovalRequestResponse decide(
            UUID orgId,
            UUID approvalRequestId,
            String approverId,
            List<String> approverRoles,
            ApprovalDecisionRequest request
    ) {
        ApprovalRequest approval = approvalRequestRepository.findByIdAndOrgId(approvalRequestId, orgId)
                .orElseThrow(() -> new EntityNotFoundException("Approval request not found: " + approvalRequestId));

        if (!"PENDING".equalsIgnoreCase(approval.getStatus())) {
            throw new IllegalStateException("Approval request is no longer PENDING (status=" + approval.getStatus() + ")");
        }

        if (approval.getExpiresAt() != null && approval.getExpiresAt().isBefore(OffsetDateTime.now())) {
            approval.setStatus("EXPIRED");
            approvalRequestRepository.save(approval);
            throw new IllegalStateException("Approval request has expired");
        }

        String storedHashHex = CanonicalJson.toHex(approval.getPayloadHash());
        if (request.expectedPayloadHashHex() != null && !request.expectedPayloadHashHex().isBlank()
                && !storedHashHex.equalsIgnoreCase(request.expectedPayloadHashHex().trim())) {
            auditLedgerService.recordEvent(
                    orgId, approverId, "USER", approverRoles,
                    "APPROVAL_PAYLOAD_MISMATCH", "approval_request", approvalRequestId.toString(),
                    approval.getProcessId(), null, null, approval.getHopId(),
                    null, null, "PAYLOAD_HASH_MISMATCH", null, "DENIED",
                    null, null
            );
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Approval payload hash mismatch; payload may have changed since request");
        }

        // SoD #1: approver cannot be requester
        if (approverId.equalsIgnoreCase(approval.getRequestedBy())) {
            auditLedgerService.recordEvent(
                    orgId, approverId, "USER", approverRoles,
                    "APPROVAL_SOD_VIOLATION", "approval_request", approvalRequestId.toString(),
                    approval.getProcessId(), null, null, approval.getHopId(),
                    null, null, "SELF_APPROVAL_DENIED", null, "DENIED",
                    null, null
            );
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Segregation of Duties violation: requester cannot approve their own request");
        }

        // SoD #2: approver cannot have acted on a previous hop of the same process
        List<String> priorActors = processHopRepository.findDistinctActorsOnProcess(orgId, approval.getProcessId());
        if (priorActors.stream().anyMatch(a -> a != null && a.equalsIgnoreCase(approverId))) {
            auditLedgerService.recordEvent(
                    orgId, approverId, "USER", approverRoles,
                    "APPROVAL_SOD_VIOLATION", "approval_request", approvalRequestId.toString(),
                    approval.getProcessId(), null, null, approval.getHopId(),
                    null, null, "PRIOR_ACTOR_APPROVAL_DENIED", null, "DENIED",
                    null, null
            );
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Segregation of Duties violation: prior actor on this process cannot approve it");
        }

        // Prevent duplicate vote from same approver
        if (approvalDecisionRepository.existsByApprovalRequestIdAndApproverId(approvalRequestId, approverId)) {
            throw new IllegalStateException("Approver has already submitted a decision on this request");
        }

        String normalizedDecision = request.decision().trim().toUpperCase();
        if (!"APPROVE".equals(normalizedDecision) && !"REJECT".equals(normalizedDecision)) {
            throw new IllegalArgumentException("Decision must be APPROVE or REJECT");
        }

        ApprovalDecision decision = ApprovalDecision.builder()
                .id(UuidV7.generate())
                .orgId(orgId)
                .approvalRequestId(approvalRequestId)
                .approverId(approverId)
                .decision(normalizedDecision)
                .comment(request.comment())
                .decidedAt(OffsetDateTime.now())
                .build();
        approvalDecisionRepository.save(decision);

        long approvedCount = approvalDecisionRepository.countByApprovalRequestIdAndDecision(approvalRequestId, "APPROVE");
        if ("REJECT".equals(normalizedDecision)) {
            approval.setStatus("REJECTED");
            updateProcessControlState(orgId, approval.getProcessId(), "BLOCKED");
        } else if (approvedCount >= approval.getRequiredApprovals()) {
            approval.setStatus("APPROVED");
            updateProcessControlState(orgId, approval.getProcessId(), "WAIVED");
        }
        approvalRequestRepository.save(approval);

        auditLedgerService.recordEvent(
                orgId, approverId, "USER", approverRoles,
                "APPROVAL_" + normalizedDecision, "approval_request", approvalRequestId.toString(),
                approval.getProcessId(), null, null, approval.getHopId(),
                null, null, approval.getReasonCode(), null, "ALLOWED",
                null, null
        );

        return toApprovalResponse(approval, (int) approvedCount);
    }

    private void updateProcessControlState(UUID orgId, UUID processId, String newControlState) {
        processInstanceRepository.findByIdAndOrgId(processId, orgId).ifPresent(proc -> {
            proc.setControlState(newControlState);
            if ("BLOCKED".equals(newControlState)) {
                proc.setStatus("BLOCKED");
            } else if ("WAIVED".equals(newControlState) && "BLOCKED".equals(proc.getStatus())) {
                proc.setStatus("ACTIVE");
            }
            proc.setUpdatedAt(OffsetDateTime.now());
            processInstanceRepository.save(proc);
        });
    }

    @Transactional(readOnly = true)
    public CursorPageResponse<ApprovalRequestResponse> listApprovals(UUID orgId, String status, String cursor, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        KeysetCursor decoded = KeysetCursor.decode(cursor);
        List<ApprovalRequest> rows = approvalRequestRepository.searchKeyset(
                orgId,
                (status == null || status.isBlank()) ? null : status.trim().toUpperCase(),
                decoded != null ? decoded.timestamp() : null,
                decoded != null ? decoded.id() : null,
                safeLimit + 1
        );

        boolean hasMore = rows.size() > safeLimit;
        List<ApprovalRequest> pageRows = hasMore ? rows.subList(0, safeLimit) : rows;
        String nextCursor = hasMore && !pageRows.isEmpty()
                ? KeysetCursor.encode(pageRows.get(pageRows.size() - 1).getCreatedAt(), pageRows.get(pageRows.size() - 1).getId())
                : null;

        List<ApprovalRequestResponse> items = pageRows.stream()
                .map(r -> toApprovalResponse(r, (int) approvalDecisionRepository.countByApprovalRequestIdAndDecision(r.getId(), "APPROVE")))
                .toList();
        return CursorPageResponse.of(items, nextCursor, items.size());
    }

    @Transactional(readOnly = true)
    public CursorPageResponse<ControlFindingResponse> listFindings(UUID orgId, String status, String severity, String cursor, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        KeysetCursor decoded = KeysetCursor.decode(cursor);
        List<ControlFinding> rows = controlFindingRepository.searchKeyset(
                orgId,
                (status == null || status.isBlank()) ? null : status.trim().toUpperCase(),
                (severity == null || severity.isBlank()) ? null : severity.trim().toUpperCase(),
                decoded != null ? decoded.timestamp() : null,
                decoded != null ? decoded.id() : null,
                safeLimit + 1
        );

        boolean hasMore = rows.size() > safeLimit;
        List<ControlFinding> pageRows = hasMore ? rows.subList(0, safeLimit) : rows;
        String nextCursor = hasMore && !pageRows.isEmpty()
                ? KeysetCursor.encode(pageRows.get(pageRows.size() - 1).getCreatedAt(), pageRows.get(pageRows.size() - 1).getId())
                : null;

        List<ControlFindingResponse> items = pageRows.stream().map(this::toFindingResponse).toList();
        return CursorPageResponse.of(items, nextCursor, items.size());
    }

    public ApprovalRequestResponse toApprovalResponse(ApprovalRequest r, int approvedCount) {
        return new ApprovalRequestResponse(
                r.getId(), r.getOrgId(), r.getProcessId(), r.getHopId(), r.getControlEvalId(),
                r.getRequestedBy(), r.getRequiredApprovals(), approvedCount,
                CanonicalJson.toHex(r.getPayloadHash()), r.getStatus(),
                r.getReasonCode(), r.getReasonText(), r.getExpiresAt(), r.getCreatedAt()
        );
    }

    public ControlFindingResponse toFindingResponse(ControlFinding f) {
        return new ControlFindingResponse(
                f.getId(), f.getOrgId(), f.getControlDefId(), f.getProcessId(), f.getHopId(),
                f.getSeverity(), f.getStatus(), f.getOwnerId(), f.getDueAt(), f.getResolvedAt(), f.getCreatedAt()
        );
    }

    private static final java.util.Set<String> VALID_FAIL_ACTIONS = java.util.Set.of(
            "BLOCK", "ROUTE_TO_APPROVAL", "ALERT", "OPEN_EXCEPTION"
    );

    private static int failActionRank(String failAction) {
        if (failAction == null) return 0;
        return switch (failAction.trim().toUpperCase()) {
            case "BLOCK" -> 4;
            case "ROUTE_TO_APPROVAL" -> 3;
            case "OPEN_EXCEPTION" -> 2;
            case "ALERT" -> 1;
            default -> 0;
        };
    }

    private static java.math.BigDecimal extractTolerance(com.fasterxml.jackson.databind.JsonNode rule) {
        if (rule == null || !rule.hasNonNull("tolerance")) {
            return java.math.BigDecimal.ZERO;
        }
        try {
            return new java.math.BigDecimal(rule.get("tolerance").asText().trim());
        } catch (NumberFormatException e) {
            return java.math.BigDecimal.ZERO;
        }
    }

    /**
     * Compliance baseline guard: an org-scoped override of a global control must be equal or stricter
     * (higher/equal fail_action rank AND lower/equal tolerance).
     */
    public static boolean isEqualOrStricterThanGlobal(
            String globalFailAction,
            com.fasterxml.jackson.databind.JsonNode globalRule,
            String orgFailAction,
            com.fasterxml.jackson.databind.JsonNode orgRule
    ) {
        if (failActionRank(orgFailAction) < failActionRank(globalFailAction)) {
            return false;
        }
        return extractTolerance(orgRule).compareTo(extractTolerance(globalRule)) <= 0;
    }

    @Transactional(readOnly = true)
    public List<ControlDefinitionResponse> listControlDefinitions(UUID orgId) {
        return controlDefinitionRepository.findVisibleByOrgId(orgId).stream()
                .map(this::toControlDefResponse)
                .toList();
    }

    @Transactional
    public ControlDefinitionResponse createControlDefinition(
            UUID orgId, String actorId, List<String> actorRoles, CreateControlDefinitionRequest req
    ) {
        String failAction = req.failAction().trim().toUpperCase();
        if (!VALID_FAIL_ACTIONS.contains(failAction)) {
            throw new IllegalArgumentException("Unsupported failAction: " + failAction + ". Allowed: " + VALID_FAIL_ACTIONS);
        }
        if (req.rule() != null && req.rule().hasNonNull("ruleType")) {
            String ruleType = req.rule().get("ruleType").asText().trim().toUpperCase();
            if (!ReconciliationControlEvaluator.SUPPORTED_RULE_TYPES.contains(ruleType)) {
                throw new IllegalArgumentException("Unsupported ruleType: " + ruleType
                        + ". Allowed: " + ReconciliationControlEvaluator.SUPPORTED_RULE_TYPES);
            }
            if (req.rule().hasNonNull("tolerance")) {
                try {
                    java.math.BigDecimal tol = new java.math.BigDecimal(req.rule().get("tolerance").asText().trim());
                    if (tol.signum() < 0) {
                        throw new IllegalArgumentException("Control rule tolerance must be >= 0");
                    }
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Control rule tolerance must be a valid non-negative decimal");
                }
            }
            for (String key : List.of("field", "referenceField", "baseField", "deltaField", "targetField", "childField")) {
                if (req.rule().hasNonNull(key)) {
                    String fname = req.rule().get(key).asText().trim();
                    if (!fname.matches("^[A-Za-z0-9_.]{1,64}$")) {
                        throw new IllegalArgumentException("Invalid control rule field name '" + key + "': " + fname);
                    }
                }
            }
        }

        boolean isGlobal = Boolean.TRUE.equals(req.global());
        if (!isGlobal) {
            controlDefinitionRepository.findLatestActiveGlobalByCode(req.code().trim()).ifPresent(globalCtrl -> {
                if (!isEqualOrStricterThanGlobal(
                        globalCtrl.getFailAction(), globalCtrl.getRuleJsonb(), failAction, req.rule())) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "Org override for control '" + req.code().trim()
                                    + "' cannot weaken mandatory global baseline (failAction must be >= "
                                    + globalCtrl.getFailAction() + " and tolerance <= "
                                    + extractTolerance(globalCtrl.getRuleJsonb()).toPlainString() + ")");
                }
            });
        }
        UUID effectiveOrgId = isGlobal ? null : orgId;
        int nextVersion = (isGlobal
                ? controlDefinitionRepository.findMaxGlobalVersion(req.code().trim())
                : controlDefinitionRepository.findMaxVersion(orgId, req.code().trim())) + 1;
        ControlDefinition def = ControlDefinition.builder()
                .id(UuidV7.generate())
                .orgId(effectiveOrgId)
                .code(req.code().trim())
                .name(req.name().trim())
                .version(nextVersion)
                .controlType(req.controlType().trim().toUpperCase())
                .processDefId(req.processDefId())
                .stepKey((req.stepKey() != null && !req.stepKey().isBlank()) ? req.stepKey().trim() : null)
                .triggerPoint(req.triggerPoint().trim().toUpperCase())
                .ruleJsonb(req.rule())
                .severity(req.severity().trim().toUpperCase())
                .failAction(failAction)
                .isActive(true)
                .createdAt(OffsetDateTime.now())
                .build();
        ControlDefinition saved = controlDefinitionRepository.save(def);

        auditLedgerService.recordEvent(
                orgId, actorId, "USER", actorRoles,
                isGlobal ? "GLOBAL_CONTROL_DEFINITION_CREATED" : "CONTROL_DEFINITION_CREATED",
                "control_definition", saved.getId().toString(),
                null, null, null, null,
                null, null, isGlobal ? "GLOBAL_CONTROL_CONFIG" : "CONTROL_CONFIG", saved.getId(), "ALLOWED",
                null, saved.getRuleJsonb()
        );
        return toControlDefResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<ControlEvaluationResponse> listProcessControlEvaluations(UUID orgId, UUID processId) {
        if (processInstanceRepository.findByIdAndOrgId(processId, orgId).isEmpty()) {
            throw new EntityNotFoundException("Process not found: " + processId);
        }
        java.util.Map<UUID, ControlDefinition> defsById = new java.util.HashMap<>();
        controlDefinitionRepository.findVisibleByOrgId(orgId)
                .forEach(d -> defsById.put(d.getId(), d));

        return controlEvaluationRepository.findByOrgIdAndProcessIdOrderByEvaluatedAtDesc(orgId, processId).stream()
                .map(ev -> {
                    ControlDefinition def = defsById.get(ev.getControlDefId());
                    String code = def != null ? def.getCode() : null;
                    String name = def != null ? def.getName() : null;
                    String ruleType = (ev.getEvidenceJsonb() != null && ev.getEvidenceJsonb().hasNonNull("ruleType"))
                            ? ev.getEvidenceJsonb().get("ruleType").asText()
                            : (def != null && def.getRuleJsonb() != null && def.getRuleJsonb().hasNonNull("ruleType")
                                ? def.getRuleJsonb().get("ruleType").asText() : null);
                    return new ControlEvaluationResponse(
                            ev.getId(), ev.getControlDefId(), code, name,
                            ev.getControlVersion() != null ? ev.getControlVersion() : 1,
                            ruleType, ev.getProcessId(), ev.getHopId(),
                            ev.getOutcome(), ev.getEvidenceJsonb(), ev.getEvaluatedAt()
                    );
                })
                .toList();
    }

    private ControlDefinitionResponse toControlDefResponse(ControlDefinition d) {
        return new ControlDefinitionResponse(
                d.getId(), d.getOrgId(), d.getOrgId() == null, d.getCode(), d.getName(), d.getVersion(),
                d.getControlType(), d.getProcessDefId(), d.getStepKey(), d.getTriggerPoint(),
                d.getRuleJsonb(), d.getSeverity(), d.getFailAction(),
                Boolean.TRUE.equals(d.getIsActive()), d.getCreatedAt()
        );
    }
}
