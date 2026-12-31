package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.entity.v2.AuditEvent;
import com.kahua.tracker.entity.v2.ProcessDefinition;
import com.kahua.tracker.entity.v2.ProcessInstance;
import com.kahua.tracker.repository.v2.ProcessDefinitionRepository;
import com.kahua.tracker.repository.v2.ProcessInstanceRepository;
import com.kahua.tracker.util.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * V2 batch ingestion service backed directly by {@link ProcessTransitionService}
 * and {@link AuditLedgerService} (legacy {@code tracker.tracking_landing_zone} was removed in V28).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BatchIngestService {

    private static final Set<String> SPAWN_ONLY_ACTIONS = Set.of("CREATE", "INIT", "START");

    private final ProcessTransitionService processTransitionService;
    private final ProcessDefinitionRepository processDefinitionRepository;
    private final ProcessInstanceRepository processInstanceRepository;
    private final AuditLedgerService auditLedgerService;
    private final ObjectMapper objectMapper;

    @Transactional
    public IngestAcceptedResponse ingestBatch(UUID orgId, String actorId, List<IngestEventItem> events) {
        UUID batchId = UuidV7.generate();
        int processed = 0;
        List<String> failedKeys = new ArrayList<>();
        List<String> failureReasons = new ArrayList<>();

        for (IngestEventItem item : events) {
            try {
                ingestSingleItem(orgId, actorId, item);
                processed++;
            } catch (Exception e) {
                log.error("Batch {} event {} failed during v2 ingestion: {}",
                        batchId, item.idempotencyKey(), e.getMessage(), e);
                failedKeys.add(item.idempotencyKey());
                failureReasons.add(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
        }

        int failedCount = failedKeys.size();
        emitBatchSummaryAudit(orgId, actorId, batchId, events.size(), processed, failedCount, failedKeys, failureReasons);

        String status = failedCount == 0 ? "ACCEPTED" : (processed > 0 ? "PARTIAL" : "FAILED");
        return new IngestAcceptedResponse(batchId, processed, status);
    }

    @Transactional
    public AuditIngestResponse ingestAudit(
            UUID orgId,
            String defaultActorId,
            String defaultActorType,
            List<String> defaultActorRoles,
            AuditIngestRequest request
    ) {
        String actorId = (request.actorId() != null && !request.actorId().isBlank())
                ? request.actorId().trim()
                : defaultActorId;
        String actorType = (request.actorType() != null && !request.actorType().isBlank())
                ? request.actorType().trim().toUpperCase()
                : defaultActorType;
        List<String> actorRoles = (request.actorRoles() != null && !request.actorRoles().isEmpty())
                ? request.actorRoles()
                : defaultActorRoles;
        String outcome = (request.outcome() != null && !request.outcome().isBlank())
                ? request.outcome().trim().toUpperCase()
                : "ALLOWED";

        UUID processId = request.processId();
        UUID rootProcessId = request.rootProcessId();
        UUID parentProcessId = request.parentProcessId();
        if (processId == null) {
            String defCode = blankToNull(request.processDefCode());
            String externalId = blankToNull(request.externalId());
            if (defCode != null && externalId != null) {
                Optional<ProcessInstance> linked = resolvePublishedDefinition(orgId, defCode)
                        .flatMap(def -> processInstanceRepository
                                .findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(
                                        orgId, def.getId(), externalId));
                if (linked.isPresent()) {
                    ProcessInstance inst = linked.get();
                    processId = inst.getId();
                    rootProcessId = inst.getRootProcessId();
                    parentProcessId = inst.getParentProcessId();
                }
            }
        }

        AuditEvent saved = auditLedgerService.recordEvent(
                orgId,
                actorId,
                actorType,
                actorRoles,
                request.action().trim(),
                request.entityType().trim(),
                request.entityId().trim(),
                processId,
                rootProcessId,
                parentProcessId,
                request.hopId(),
                request.correlationId(),
                request.requestId(),
                request.reasonCode(),
                request.controlId(),
                outcome,
                request.before(),
                request.after()
        );

        return new AuditIngestResponse(
                saved.getId(),
                saved.getOrgId(),
                saved.getAction(),
                saved.getEntityType(),
                saved.getEntityId(),
                saved.getOutcome(),
                saved.getOccurredAt()
        );
    }

    private void ingestSingleItem(UUID orgId, String actorId, IngestEventItem item) {
        String defCode = item.processDefCode().trim();
        String rawAction = item.action() != null ? item.action().trim().toUpperCase() : "CREATE";
        String externalId = blankToNull(item.externalId());

        Optional<ProcessInstance> existingOpt = Optional.empty();
        if (externalId != null) {
            Optional<ProcessDefinition> defOpt = resolvePublishedDefinition(orgId, defCode);
            if (defOpt.isPresent()) {
                existingOpt = processInstanceRepository
                        .findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(
                                orgId, defOpt.get().getId(), externalId);
            }
        }

        if (existingOpt.isPresent()) {
            ProcessInstance existing = existingOpt.get();
            String transitionAction = SPAWN_ONLY_ACTIONS.contains(rawAction) ? "ADVANCE" : rawAction;
            processTransitionService.transition(
                    orgId,
                    existing.getId(),
                    actorId,
                    List.of("SERVICE"),
                    new ProcessTransitionRequest(
                            transitionAction,
                            item.stepKey(),
                            item.handoffTo(),
                            "INGEST_EVENT",
                            null,
                            item.idempotencyKey(),
                            item.payload()
                    )
            );
            return;
        }

        UUID resolvedParentProcessId = resolveParentProcessId(orgId, item);
        var spawned = processTransitionService.spawnProcess(
                orgId,
                defCode,
                resolvedParentProcessId,
                item.parentHopId(),
                externalId,
                item.idempotencyKey(),
                item.ownerId() != null ? item.ownerId() : actorId,
                item.payload(),
                actorId,
                List.of("SERVICE")
        );

        if (!SPAWN_ONLY_ACTIONS.contains(rawAction)) {
            processTransitionService.transition(
                    orgId,
                    spawned.id(),
                    actorId,
                    List.of("SERVICE"),
                    new ProcessTransitionRequest(
                            rawAction,
                            item.stepKey(),
                            item.handoffTo(),
                            "INGEST_EVENT",
                            null,
                            item.idempotencyKey(),
                            item.payload()
                    )
            );
        }
    }

    private UUID resolveParentProcessId(UUID orgId, IngestEventItem item) {
        if (item.parentProcessId() != null) {
            return item.parentProcessId();
        }
        String parentDefCode = blankToNull(item.parentProcessDefCode());
        String parentExternalId = blankToNull(item.parentExternalId());
        if (parentDefCode == null || parentExternalId == null) {
            return null;
        }

        return resolvePublishedDefinition(orgId, parentDefCode)
                .flatMap(parentDef -> processInstanceRepository
                        .findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(
                                orgId, parentDef.getId(), parentExternalId))
                .map(ProcessInstance::getId)
                .orElse(null);
    }

    private Optional<ProcessDefinition> resolvePublishedDefinition(UUID orgId, String code) {
        return processDefinitionRepository
                .findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, code, "PUBLISHED")
                .or(() -> processDefinitionRepository
                        .findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc(code, "PUBLISHED"));
    }

    private void emitBatchSummaryAudit(
            UUID orgId,
            String actorId,
            UUID batchId,
            int totalCount,
            int processedCount,
            int failedCount,
            List<String> failedKeys,
            List<String> failureReasons
    ) {
        ObjectNode summary = objectMapper.createObjectNode()
                .put("batchId", batchId.toString())
                .put("totalCount", totalCount)
                .put("processedCount", processedCount)
                .put("failedCount", failedCount);

        if (failedCount > 0) {
            ArrayNode keysNode = summary.putArray("failedIdempotencyKeys");
            failedKeys.forEach(keysNode::add);
            ArrayNode reasonsNode = summary.putArray("failureReasons");
            failureReasons.forEach(reasonsNode::add);

            auditLedgerService.recordEvent(
                    orgId,
                    actorId != null ? actorId : "system",
                    "SERVICE",
                    List.of("SERVICE"),
                    "DEAD_LETTER",
                    "INGEST_BATCH",
                    batchId.toString(),
                    null, null, null, null,
                    null, batchId.toString(),
                    "INGEST_FAILED",
                    null,
                    "BREACH",
                    null,
                    summary
            );
        }

        if (failedCount == 0 || processedCount > 0) {
            auditLedgerService.recordEvent(
                    orgId,
                    actorId != null ? actorId : "system",
                    "SERVICE",
                    List.of("SERVICE"),
                    "BATCH_COMPLETED",
                    "INGEST_BATCH",
                    batchId.toString(),
                    null, null, null, null,
                    null, batchId.toString(),
                    "INGEST_BATCH",
                    null,
                    "ALLOWED",
                    null,
                    summary
            );
        }
    }

    /**
     * Retained for internal batch task webhook compatibility.
     */
    public int processBatch(UUID batchId, String workerId) {
        log.info("processBatch invoked for batch {} by worker {} (v2 ingestion is processed directly)", batchId, workerId);
        return 0;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
