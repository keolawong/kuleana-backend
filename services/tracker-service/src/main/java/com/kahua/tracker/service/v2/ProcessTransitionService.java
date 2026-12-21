package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kahua.tracker.dto.v2.CursorPageResponse;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.*;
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

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Deterministic Process Hierarchy & Step/Hop State Machine.
 * Enforces:
 * 1. Parent-child invariants (no completing parent with open children; no active child under cancelled parent)
 * 2. Legal state transitions & idempotency
 * 3. Preventative control evaluation (BLOCK / ROUTE_TO_APPROVAL)
 * 4. Same-transaction append-only audit event recording
 * 5. Denormalized parent roll-up counters
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProcessTransitionService {

    private static final Set<String> TERMINAL_STATUSES = Set.of("COMPLETED", "FAILED", "CANCELLED");
    private static final Set<String> VALID_OVERRIDE_REASONS = Set.of(
            "CUSTOMER_ESCALATION", "SYSTEM_ERROR", "REGULATORY", "DATA_CORRECTION", "EMERGENCY"
    );

    private final ProcessDefinitionRepository definitionRepository;
    private final ProcessStepDefinitionRepository stepDefinitionRepository;
    private final ProcessStepEdgeRepository stepEdgeRepository;
    private final ProcessInstanceRepository processInstanceRepository;
    private final ProcessHopRepository processHopRepository;
    private final ControlDefinitionRepository controlDefinitionRepository;
    private final ControlEvaluationRepository controlEvaluationRepository;
    private final ControlFindingRepository controlFindingRepository;
    private final ControlAndApprovalService controlAndApprovalService;
    private final ReconciliationControlEvaluator reconciliationControlEvaluator;
    private final AuditLedgerService auditLedgerService;
    private final DashboardAndStreamService dashboardAndStreamService;
    private final ObjectMapper objectMapper;

    /**
     * Spawns a new root or child process instance with UUIDv7 PK, computed depth, and ltree path.
     */
    @Transactional
    public ProcessSummaryResponse spawnProcess(
            UUID orgId,
            String processDefCode,
            UUID parentProcessId,
            UUID parentHopId,
            String externalId,
            String idempotencyKey,
            String ownerId,
            JsonNode metadata,
            String actorId,
            List<String> actorRoles
    ) {
        // Idempotency check
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<ProcessInstance> existing = processInstanceRepository.findByOrgIdAndIdempotencyKey(orgId, idempotencyKey.trim());
            if (existing.isPresent()) {
                return toSummary(existing.get());
            }
        }

        // Hybrid resolution: org-scoped published definition first, fallback to global (org_id IS NULL)
        ProcessDefinition def = definitionRepository
                .findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, processDefCode.trim(), "PUBLISHED")
                .or(() -> definitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc(
                        processDefCode.trim(), "PUBLISHED"))
                .orElseThrow(() -> new EntityNotFoundException("No published process definition found for code: " + processDefCode));

        List<ProcessStepDefinition> steps = stepDefinitionRepository.findByProcessDefIdOrderBySeqHintAsc(def.getId());
        String firstStepKey = steps.isEmpty() ? null : steps.get(0).getStepKey();

        UUID id = UuidV7.generate();
        OffsetDateTime now = OffsetDateTime.now();
        UUID rootId = id;
        short depth = 0;
        String path = UuidV7.toLtreeLabel(id);
        ProcessInstance parent = null;

        if (parentProcessId != null) {
            parent = processInstanceRepository.findByIdAndOrgId(parentProcessId, orgId)
                    .orElseThrow(() -> new EntityNotFoundException("Parent process not found: " + parentProcessId));
            if ("CANCELLED".equalsIgnoreCase(parent.getStatus())) {
                throw new IllegalStateException("Cannot spawn child process under a CANCELLED parent: " + parentProcessId);
            }
            rootId = parent.getRootProcessId();
            depth = (short) (parent.getDepth() + 1);
            path = parent.getPath() + "." + UuidV7.toLtreeLabel(id);
        }

        OffsetDateTime slaDueAt = (def.getDefaultSlaSeconds() != null && def.getDefaultSlaSeconds() > 0)
                ? now.plusSeconds(def.getDefaultSlaSeconds())
                : null;

        ProcessInstance instance = ProcessInstance.builder()
                .id(id)
                .orgId(orgId)
                .processDefId(def.getId())
                .externalId(externalId)
                .idempotencyKey((idempotencyKey != null && !idempotencyKey.isBlank()) ? idempotencyKey.trim() : null)
                .rootProcessId(rootId)
                .parentProcessId(parentProcessId)
                .parentHopId(parentHopId)
                .depth(depth)
                .path(path)
                .status("ACTIVE")
                .controlState("CLEAR")
                .ownerId(ownerId != null ? ownerId : actorId)
                .currentStepKey(firstStepKey)
                .completedSteps(0)
                .totalSteps(steps.size())
                .childCount(0)
                .failedChildCount(0)
                .slaDueAt(slaDueAt)
                .startedAt(now)
                .metadataJsonb(metadata)
                .createdAt(now)
                .updatedAt(now)
                .build();

        processInstanceRepository.save(instance);

        if (parent != null) {
            parent.setChildCount(parent.getChildCount() + 1);
            parent.setUpdatedAt(now);
            processInstanceRepository.save(parent);
        }

        // Create initial hop if definition has steps
        UUID firstHopId = null;
        if (!steps.isEmpty()) {
            ProcessStepDefinition firstStep = steps.get(0);
            OffsetDateTime hopSla = (firstStep.getSlaSeconds() != null && firstStep.getSlaSeconds() > 0)
                    ? now.plusSeconds(firstStep.getSlaSeconds())
                    : null;
            firstHopId = UuidV7.generate();
            ProcessHop hop = ProcessHop.builder()
                    .id(firstHopId)
                    .orgId(orgId)
                    .processId(id)
                    .processCreatedAt(now)
                    .rootProcessId(rootId)
                    .stepDefId(firstStep.getId())
                    .stepKey(firstStep.getStepKey())
                    .hopSeq(1)
                    .attemptNo((short) 1)
                    .status("IN_PROGRESS")
                    .actorId(actorId)
                    .actorType("USER")
                    .handoffTo(instance.getOwnerId())
                    .slaDueAt(hopSla)
                    .startedAt(now)
                    .payloadJsonb(metadata)
                    .createdAt(now)
                    .build();
            processHopRepository.save(hop);
        }

        auditLedgerService.recordEvent(
                orgId, actorId, "USER", actorRoles,
                "PROCESS_CREATED", "process_instance", id.toString(),
                id, rootId, parentProcessId, firstHopId,
                null, null, null, null, "ALLOWED",
                null, objectMapper.valueToTree(toSummary(instance))
        );

        dashboardAndStreamService.publishStreamEvent(orgId, "PROCESS_CREATED", id, rootId, "ACTIVE");
        return toSummary(instance);
    }

    /**
     * Executes a validated state transition / hop advancement on a process instance.
     */
    @Transactional
    public ProcessTransitionResponse transition(
            UUID orgId,
            UUID processId,
            String actorId,
            List<String> actorRoles,
            ProcessTransitionRequest request
    ) {
        ProcessInstance proc = processInstanceRepository.findByIdAndOrgId(processId, orgId)
                .orElseThrow(() -> new EntityNotFoundException("Process not found: " + processId));

        if (TERMINAL_STATUSES.contains(proc.getStatus())) {
            throw new IllegalStateException("Process is already in terminal state: " + proc.getStatus());
        }

        String action = request.action().trim().toUpperCase();
        JsonNode beforeSnapshot = objectMapper.valueToTree(toSummary(proc));
        OffsetDateTime now = OffsetDateTime.now();

        // Parent-child invariant: cannot complete parent while open children exist
        if ("COMPLETE".equals(action)) {
            long openChildren = processInstanceRepository.countOpenChildren(orgId, processId);
            if (openChildren > 0) {
                auditLedgerService.recordEvent(
                        orgId, actorId, "USER", actorRoles,
                        "TRANSITION_BLOCKED_OPEN_CHILDREN", "process_instance", processId.toString(),
                        processId, proc.getRootProcessId(), proc.getParentProcessId(), null,
                        null, null, "OPEN_CHILDREN_EXIST", null, "DENIED",
                        beforeSnapshot, null
                );
                throw new IllegalStateException(
                        "Cannot complete process while " + openChildren + " child process(es) remain open");
            }
        }

        // Fetch hop history once for both preventative controls and hop completion
        List<ProcessHop> hops = processHopRepository.findByOrgIdAndProcessIdOrderByHopSeqAscAttemptNoAsc(orgId, processId);
        ProcessHop currentHop = hops.stream()
                .filter(h -> "IN_PROGRESS".equals(h.getStatus()) || "WAITING_CONTROL".equals(h.getStatus()) || "AWAITING_APPROVAL".equals(h.getStatus()))
                .reduce((first, second) -> second)
                .orElse(null);

        // Hybrid preventative & reconciliation control pipeline:
        // Global controls are the compliance baseline. An org control with the same code overrides a global control
        // ONLY if it is equal or stricter (defense-in-depth alongside create-time validation).
        List<ControlDefinition> visibleControls = controlDefinitionRepository
                .findVisibleActiveByControlTypeAndTriggerPoint(orgId, "PREVENTATIVE", "PRE_TRANSITION");
        Map<String, ControlDefinition> effectiveControlsByCode = new LinkedHashMap<>();
        for (ControlDefinition c : visibleControls) {
            String key = c.getCode() != null ? c.getCode().trim().toUpperCase() : c.getId().toString();
            ControlDefinition existing = effectiveControlsByCode.get(key);
            if (existing == null) {
                effectiveControlsByCode.put(key, c);
            } else if (existing.getOrgId() == null && c.getOrgId() != null) {
                // Org override vs global baseline: enforce strictest
                if (ControlAndApprovalService.isEqualOrStricterThanGlobal(
                        existing.getFailAction(), existing.getRuleJsonb(),
                        c.getFailAction(), c.getRuleJsonb())) {
                    effectiveControlsByCode.put(key, c);
                }
            } else {
                // Newer version within same scope
                effectiveControlsByCode.put(key, c);
            }
        }
        List<ControlDefinition> controls = new ArrayList<>(effectiveControlsByCode.values());
        List<ProcessInstance> directChildren = null;
        List<JsonNode> childPayloads = null;

        for (ControlDefinition ctrl : controls) {
            if (ctrl.getProcessDefId() != null && !ctrl.getProcessDefId().equals(proc.getProcessDefId())) {
                continue;
            }
            if (ctrl.getStepKey() != null && !ctrl.getStepKey().equals(proc.getCurrentStepKey())) {
                continue;
            }

            // Lazy-load direct children only when a child-sum control is evaluated
            String ruleType = (ctrl.getRuleJsonb() != null && ctrl.getRuleJsonb().hasNonNull("ruleType"))
                    ? ctrl.getRuleJsonb().get("ruleType").asText().trim().toUpperCase()
                    : null;
            if (ruleType != null && ruleType.startsWith("CHILD_") && directChildren == null) {
                directChildren = processInstanceRepository.findByOrgIdAndParentProcessId(orgId, processId);
                childPayloads = new ArrayList<>(directChildren.size());
                for (ProcessInstance child : directChildren) {
                    List<ProcessHop> childHops = processHopRepository
                            .findByOrgIdAndProcessIdOrderByHopSeqAscAttemptNoAsc(orgId, child.getId());
                    JsonNode latestChildPayload = null;
                    for (int i = childHops.size() - 1; i >= 0; i--) {
                        if (childHops.get(i).getPayloadJsonb() != null) {
                            latestChildPayload = childHops.get(i).getPayloadJsonb();
                            break;
                        }
                    }
                    childPayloads.add(latestChildPayload != null ? latestChildPayload : child.getMetadataJsonb());
                }
            }

            ReconciliationControlEvaluator.EvaluationResult evalResult;
            if (ruleType != null && ReconciliationControlEvaluator.SUPPORTED_RULE_TYPES.contains(ruleType)) {
                evalResult = reconciliationControlEvaluator.evaluate(
                        ctrl, proc, hops, request.payload(), directChildren, childPayloads);
            } else {
                // Legacy non-reconciliation preventative rule defaults to FAIL for ROUTE_TO_APPROVAL / BLOCK
                evalResult = new ReconciliationControlEvaluator.EvaluationResult("FAIL", null);
            }

            JsonNode safeEvidence = evalResult.evidence() != null
                    ? com.kahua.tracker.util.PiiRedactor.redact(evalResult.evidence())
                    : objectMapper.createObjectNode().put("controlCode", ctrl.getCode()).put("outcome", evalResult.outcome());

            ControlEvaluation eval = controlEvaluationRepository.save(ControlEvaluation.builder()
                    .id(UuidV7.generate())
                    .orgId(orgId)
                    .controlDefId(ctrl.getId())
                    .controlVersion(ctrl.getVersion() != null ? ctrl.getVersion() : 1)
                    .processId(processId)
                    .hopId(currentHop != null ? currentHop.getId() : null)
                    .outcome(evalResult.outcome())
                    .evidenceJsonb(safeEvidence)
                    .evaluatedAt(now)
                    .build());

            String auditOutcome = evalResult.isPass() ? "ALLOWED"
                    : ("FAIL".equals(evalResult.outcome())
                        ? ("ALERT".equalsIgnoreCase(ctrl.getFailAction()) || "OPEN_EXCEPTION".equalsIgnoreCase(ctrl.getFailAction()) ? "BREACH" : "DENIED")
                        : "ALLOWED");
            auditLedgerService.recordEvent(
                    orgId, actorId, "USER", actorRoles,
                    "CONTROL_EVALUATED", "control_evaluation", eval.getId().toString(),
                    processId, proc.getRootProcessId(), proc.getParentProcessId(), currentHop != null ? currentHop.getId() : null,
                    null, null, ctrl.getCode(), ctrl.getId(), auditOutcome,
                    beforeSnapshot, evalResult.evidence()
            );

            if (!evalResult.isFail()) {
                continue;
            }

            String failAction = ctrl.getFailAction() != null ? ctrl.getFailAction().trim().toUpperCase() : "BLOCK";
            if ("BLOCK".equals(failAction)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Control " + ctrl.getCode() + " blocked transition: " + evalResult.message());
            }

            if ("ROUTE_TO_APPROVAL".equals(failAction)) {
                if (currentHop != null) {
                    currentHop.setStatus("AWAITING_APPROVAL");
                    processHopRepository.save(currentHop);
                }

                ApprovalRequest approval = controlAndApprovalService.createApprovalRequest(
                        orgId, processId, currentHop != null ? currentHop.getId() : null, eval.getId(), actorId, 1,
                        CanonicalJson.serialize(request),
                        request.reasonCode() != null ? request.reasonCode() : "CONTROL_APPROVAL_REQUIRED",
                        request.comment() != null ? request.comment()
                                : "Routed for four-eyes approval by control " + ctrl.getCode() + ": " + evalResult.message(),
                        24
                );

                proc.setControlState("PENDING_APPROVAL");
                proc.setStatus("BLOCKED_ON_CONTROL");
                proc.setUpdatedAt(now);
                processInstanceRepository.save(proc);

                dashboardAndStreamService.publishStreamEvent(orgId, "CONTROL_PENDING_APPROVAL", processId, proc.getRootProcessId(), "BLOCKED_ON_CONTROL");
                return new ProcessTransitionResponse(
                        processId, proc.getStatus(), proc.getControlState(), proc.getCurrentStepKey(),
                        currentHop != null ? currentHop.getId() : null, approval.getId(),
                        "Transition routed to four-eyes approval by control " + ctrl.getCode());
            }

            if ("ALERT".equals(failAction) || "OPEN_EXCEPTION".equals(failAction)) {
                proc.setControlState("BREACHED");
                controlFindingRepository.save(ControlFinding.builder()
                        .id(UuidV7.generate())
                        .orgId(orgId)
                        .controlDefId(ctrl.getId())
                        .processId(processId)
                        .hopId(currentHop != null ? currentHop.getId() : null)
                        .severity(ctrl.getSeverity() != null ? ctrl.getSeverity() : "HIGH")
                        .status("OPEN")
                        .summary("[" + ctrl.getCode() + "] " + evalResult.message())
                        .ownerId(proc.getOwnerId())
                        .dueAt(now.plusHours(24))
                        .createdAt(now)
                        .build());
                dashboardAndStreamService.publishStreamEvent(orgId, "CONTROL_BREACHED", processId, proc.getRootProcessId(), proc.getStatus());
            }
        }

        // Complete current active hop if present

        if (currentHop != null && !"RETRY".equals(action)) {
            currentHop.setStatus("FAIL".equals(action) ? "FAILED" : ("SKIP".equals(action) ? "SKIPPED" : "COMPLETED"));
            currentHop.setCompletedAt(now);
            if (currentHop.getStartedAt() != null) {
                currentHop.setDurationMs(Duration.between(currentHop.getStartedAt(), now).toMillis());
            }
            processHopRepository.save(currentHop);
        }

        UUID newHopId = null;
        int nextSeq = processHopRepository.findMaxHopSeq(orgId, processId) + 1;

        switch (action) {
            case "ADVANCE", "START", "SKIP" -> {
                String nextStepKey = resolveNextStepKey(proc, request.targetStepKey());
                proc.setCompletedSteps(proc.getCompletedSteps() + 1);
                if (nextStepKey == null) {
                    proc.setStatus("COMPLETED");
                    proc.setCompletedAt(now);
                    proc.setCurrentStepKey(null);
                    rollUpParentOnTerminal(orgId, proc, false);
                } else {
                    proc.setStatus("ACTIVE");
                    if (!"BREACHED".equals(proc.getControlState())) {
                        proc.setControlState("CLEAR");
                    }
                    proc.setCurrentStepKey(nextStepKey);
                    newHopId = createHop(orgId, proc, nextStepKey, nextSeq, (short) 1, actorId, request.handoffTo(), request.payload(), now);
                }
            }
            case "RETRY" -> {
                short attempt = (short) ((currentHop != null ? currentHop.getAttemptNo() : 0) + 1);
                String stepKey = currentHop != null ? currentHop.getStepKey() : proc.getCurrentStepKey();
                proc.setStatus("ACTIVE");
                newHopId = createHop(orgId, proc, stepKey, nextSeq, attempt, actorId, request.handoffTo(), request.payload(), now);
            }
            case "COMPLETE" -> {
                proc.setStatus("COMPLETED");
                proc.setCompletedAt(now);
                proc.setCompletedSteps(Math.max(proc.getCompletedSteps(), proc.getTotalSteps()));
                rollUpParentOnTerminal(orgId, proc, false);
            }
            case "FAIL" -> {
                proc.setStatus("FAILED");
                proc.setCompletedAt(now);
                rollUpParentOnTerminal(orgId, proc, true);
            }
            case "CANCEL" -> {
                proc.setStatus("CANCELLED");
                proc.setCompletedAt(now);
                rollUpParentOnTerminal(orgId, proc, false);
            }
            default -> throw new IllegalArgumentException("Unsupported transition action: " + action);
        }

        proc.setUpdatedAt(now);
        processInstanceRepository.save(proc);

        JsonNode afterSnapshot = objectMapper.valueToTree(toSummary(proc));
        auditLedgerService.recordEvent(
                orgId, actorId, "USER", actorRoles,
                "PROCESS_" + action, "process_instance", processId.toString(),
                processId, proc.getRootProcessId(), proc.getParentProcessId(), newHopId,
                null, null, request.reasonCode(), null, "ALLOWED",
                beforeSnapshot, afterSnapshot
        );

        dashboardAndStreamService.publishStreamEvent(orgId, "PROCESS_" + action, processId, proc.getRootProcessId(), proc.getStatus());
        return new ProcessTransitionResponse(
                processId, proc.getStatus(), proc.getControlState(), proc.getCurrentStepKey(),
                newHopId, null, "Transition applied: " + action);
    }

    /**
     * Requests a controlled override/exception with mandatory reason_code, justification, and ticket reference.
     * Always routes through four-eyes approval; emergency break-glass sets 24h post-review marker.
     */
    @Transactional
    public ProcessTransitionResponse requestOverride(
            UUID orgId, UUID processId, String actorId, List<String> actorRoles, ProcessOverrideRequest request
    ) {
        String reasonCode = request.reasonCode().trim().toUpperCase();
        if (!VALID_OVERRIDE_REASONS.contains(reasonCode)) {
            throw new IllegalArgumentException("Invalid override reasonCode: " + reasonCode + ". Allowed: " + VALID_OVERRIDE_REASONS);
        }

        ProcessInstance proc = processInstanceRepository.findByIdAndOrgId(processId, orgId)
                .orElseThrow(() -> new EntityNotFoundException("Process not found: " + processId));

        ApprovalRequest approval = controlAndApprovalService.createApprovalRequest(
                orgId, processId, null, null, actorId, 1,
                CanonicalJson.serialize(request),
                reasonCode,
                request.reasonText() + " [ticket=" + request.ticketRef() + "]",
                Boolean.TRUE.equals(request.emergencyBreakGlass()) ? 24 : 72
        );

        proc.setControlState("PENDING_APPROVAL");
        proc.setUpdatedAt(OffsetDateTime.now());
        processInstanceRepository.save(proc);

        auditLedgerService.recordEvent(
                orgId, actorId, "USER", actorRoles,
                "PROCESS_OVERRIDE_REQUESTED", "process_instance", processId.toString(),
                processId, proc.getRootProcessId(), proc.getParentProcessId(), null,
                null, null, reasonCode, null, "ALLOWED",
                null, objectMapper.valueToTree(request)
        );

        dashboardAndStreamService.publishStreamEvent(orgId, "OVERRIDE_REQUESTED", processId, proc.getRootProcessId(), proc.getStatus());
        return new ProcessTransitionResponse(
                processId, proc.getStatus(), proc.getControlState(), proc.getCurrentStepKey(),
                null, approval.getId(), "Override request submitted for four-eyes approval");
    }

    private UUID createHop(
            UUID orgId, ProcessInstance proc, String stepKey, int hopSeq, short attemptNo,
            String actorId, String handoffTo, JsonNode payload, OffsetDateTime now
    ) {
        ProcessStepDefinition stepDef = stepDefinitionRepository
                .findByProcessDefIdAndStepKey(proc.getProcessDefId(), stepKey)
                .orElse(null);

        OffsetDateTime slaDue = (stepDef != null && stepDef.getSlaSeconds() != null && stepDef.getSlaSeconds() > 0)
                ? now.plusSeconds(stepDef.getSlaSeconds())
                : null;

        UUID hopId = UuidV7.generate();
        ProcessHop hop = ProcessHop.builder()
                .id(hopId)
                .orgId(orgId)
                .processId(proc.getId())
                .processCreatedAt(proc.getCreatedAt())
                .rootProcessId(proc.getRootProcessId())
                .stepDefId(stepDef != null ? stepDef.getId() : null)
                .stepKey(stepKey != null ? stepKey : "UNKNOWN")
                .hopSeq(hopSeq)
                .attemptNo(attemptNo)
                .status("IN_PROGRESS")
                .actorId(actorId)
                .actorType("USER")
                .handoffFrom(actorId)
                .handoffTo(handoffTo != null ? handoffTo : proc.getOwnerId())
                .slaDueAt(slaDue)
                .startedAt(now)
                .payloadJsonb(payload)
                .createdAt(now)
                .build();
        processHopRepository.save(hop);
        return hopId;
    }

    private String resolveNextStepKey(ProcessInstance proc, String explicitTarget) {
        if (explicitTarget != null && !explicitTarget.isBlank()) {
            return explicitTarget.trim();
        }
        List<ProcessStepDefinition> steps = stepDefinitionRepository.findByProcessDefIdOrderBySeqHintAsc(proc.getProcessDefId());
        if (steps.isEmpty()) {
            return null;
        }
        if (proc.getCurrentStepKey() == null) {
            return steps.get(0).getStepKey();
        }

        // Check DAG edges first
        Optional<ProcessStepDefinition> currentOpt = steps.stream()
                .filter(s -> s.getStepKey().equals(proc.getCurrentStepKey()))
                .findFirst();
        if (currentOpt.isPresent()) {
            List<ProcessStepEdge> edges = stepEdgeRepository.findByProcessDefIdAndFromStepId(proc.getProcessDefId(), currentOpt.get().getId());
            if (!edges.isEmpty()) {
                UUID nextStepId = edges.get(0).getToStepId();
                return steps.stream()
                        .filter(s -> s.getId().equals(nextStepId))
                        .map(ProcessStepDefinition::getStepKey)
                        .findFirst()
                        .orElse(null);
            }
            // Linear fallback by seqHint order
            int idx = steps.indexOf(currentOpt.get());
            if (idx >= 0 && idx + 1 < steps.size()) {
                return steps.get(idx + 1).getStepKey();
            }
        }
        return null;
    }

    private void rollUpParentOnTerminal(UUID orgId, ProcessInstance child, boolean failed) {
        if (child.getParentProcessId() == null) {
            return;
        }
        processInstanceRepository.findByIdAndOrgId(child.getParentProcessId(), orgId).ifPresent(parent -> {
            if (failed) {
                parent.setFailedChildCount(parent.getFailedChildCount() + 1);
            }
            parent.setUpdatedAt(OffsetDateTime.now());
            processInstanceRepository.save(parent);
        });
    }

    @Transactional(readOnly = true)
    public CursorPageResponse<ProcessSummaryResponse> searchProcesses(
            UUID orgId, boolean rootOnly, String status, String controlState, String ownerId,
            String currentStepKey, OffsetDateTime fromTs, OffsetDateTime toTs, String search,
            String cursor, int limit
    ) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        KeysetCursor decoded = KeysetCursor.decode(cursor);
        List<ProcessInstance> rows = processInstanceRepository.searchKeyset(
                orgId, rootOnly,
                blankToNull(status), blankToNull(controlState), blankToNull(ownerId),
                blankToNull(currentStepKey), fromTs, toTs, blankToNull(search),
                decoded != null ? decoded.timestamp() : null,
                decoded != null ? decoded.id() : null,
                safeLimit + 1
        );

        boolean hasMore = rows.size() > safeLimit;
        List<ProcessInstance> pageRows = hasMore ? rows.subList(0, safeLimit) : rows;
        String nextCursor = hasMore && !pageRows.isEmpty()
                ? KeysetCursor.encode(pageRows.get(pageRows.size() - 1).getCreatedAt(), pageRows.get(pageRows.size() - 1).getId())
                : null;

        List<ProcessSummaryResponse> items = pageRows.stream().map(this::toSummary).toList();
        return CursorPageResponse.of(items, nextCursor, items.size());
    }

    @Transactional(readOnly = true)
    public ProcessSummaryResponse getProcess(UUID orgId, UUID processId) {
        ProcessInstance proc = processInstanceRepository.findByIdAndOrgId(processId, orgId)
                .orElseThrow(() -> new EntityNotFoundException("Process not found: " + processId));
        return toSummary(proc);
    }

    @Transactional(readOnly = true)
    public CursorPageResponse<ProcessSummaryResponse> getChildren(UUID orgId, UUID parentId, String cursor, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        KeysetCursor decoded = KeysetCursor.decode(cursor);
        List<ProcessInstance> rows = processInstanceRepository.findChildrenKeyset(
                orgId, parentId,
                decoded != null ? decoded.timestamp() : null,
                decoded != null ? decoded.id() : null,
                safeLimit + 1
        );

        boolean hasMore = rows.size() > safeLimit;
        List<ProcessInstance> pageRows = hasMore ? rows.subList(0, safeLimit) : rows;
        String nextCursor = hasMore && !pageRows.isEmpty()
                ? KeysetCursor.encode(pageRows.get(pageRows.size() - 1).getCreatedAt(), pageRows.get(pageRows.size() - 1).getId())
                : null;

        return CursorPageResponse.of(pageRows.stream().map(this::toSummary).toList(), nextCursor, pageRows.size());
    }

    @Transactional(readOnly = true)
    public List<HopExecutionResponse> getSteps(UUID orgId, UUID processId) {
        if (processInstanceRepository.findByIdAndOrgId(processId, orgId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Process not found: " + processId);
        }
        return processHopRepository.findByOrgIdAndProcessIdOrderByHopSeqAscAttemptNoAsc(orgId, processId).stream()
                .map(h -> new HopExecutionResponse(
                        h.getId(), h.getProcessId(), h.getStepDefId(), h.getStepKey(),
                        h.getHopSeq(), h.getAttemptNo(), h.getStatus(), h.getActorId(), h.getActorType(),
                        h.getHandoffFrom(), h.getHandoffTo(), h.getSlaDueAt(), h.getStartedAt(),
                        h.getCompletedAt(), h.getDurationMs(), h.getPayloadJsonb(), h.getErrorJsonb(),
                        h.getCreatedAt()
                )).toList();
    }

    public ProcessSummaryResponse toSummary(ProcessInstance p) {
        return new ProcessSummaryResponse(
                p.getId(), p.getOrgId(), p.getProcessDefId(), p.getExternalId(),
                p.getRootProcessId(), p.getParentProcessId(), p.getParentHopId(),
                p.getDepth(), p.getPath(), p.getStatus(), p.getControlState(),
                p.getOwnerId(), p.getCurrentStepKey(), p.getCompletedSteps(),
                p.getTotalSteps(), p.getChildCount(), p.getFailedChildCount(),
                p.getSlaDueAt(), p.getStartedAt(), p.getCompletedAt(),
                p.getMetadataJsonb(), p.getCreatedAt(), p.getUpdatedAt()
        );
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
