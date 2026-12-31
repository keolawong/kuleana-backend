package com.kahua.tracker.dto.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class AuditAndControlDtos {

    private AuditAndControlDtos() {}

    public record AuditEventResponse(
            UUID id,
            UUID orgId,
            Long seq,
            OffsetDateTime occurredAt,
            String actorId,
            String actorType,
            List<String> actorRoles,
            String action,
            String entityType,
            String entityId,
            UUID processId,
            UUID rootProcessId,
            UUID parentProcessId,
            UUID hopId,
            String correlationId,
            String requestId,
            String reasonCode,
            UUID controlId,
            String outcome,
            JsonNode before,
            JsonNode after,
            String prevHashHex,
            String hashHex,
            OffsetDateTime sealedAt
    ) {}

    public record AuditVerifyResponse(
            UUID orgId,
            boolean intact,
            long checkedEvents,
            Long firstBrokenSeq,
            String detail,
            String latestHashHex,
            OffsetDateTime verifiedAt
    ) {}

    public record AuditExportRequest(
            UUID processId,
            UUID rootProcessId,
            Long fromSeq,
            Long toSeq,
            String format // JSONL | CSV
    ) {}

    public record AuditExportResponse(
            UUID exportId,
            UUID orgId,
            String status,
            int eventCount,
            Long fromSeq,
            Long toSeq,
            String manifestSha256,
            String exportedBy,
            OffsetDateTime createdAt,
            String content
    ) {}

    public record ApprovalRequestResponse(
            UUID id,
            UUID orgId,
            UUID processId,
            UUID hopId,
            UUID controlEvalId,
            String requestedBy,
            int requiredApprovals,
            int approvedCount,
            String payloadHashHex,
            String status,
            String reasonCode,
            String reasonText,
            OffsetDateTime expiresAt,
            OffsetDateTime createdAt
    ) {}

    public record ApprovalDecisionRequest(
            @NotBlank String decision, // APPROVE | REJECT
            @NotBlank @Size(min = 5, max = 2000) String comment,
            String expectedPayloadHashHex
    ) {}

    public record ControlFindingResponse(
            UUID id,
            UUID orgId,
            UUID controlDefId,
            UUID processId,
            UUID hopId,
            String severity,
            String status,
            String ownerId,
            OffsetDateTime dueAt,
            OffsetDateTime resolvedAt,
            OffsetDateTime createdAt
    ) {}

    public record CreateControlDefinitionRequest(
            @NotBlank String code,
            @NotBlank String name,
            String description,
            @NotBlank String controlType, // PREVENTATIVE | DETECTIVE
            UUID processDefId,
            String stepKey,
            @NotBlank String triggerPoint, // PRE_TRANSITION | POST_TRANSITION | SCHEDULED
            JsonNode rule,
            @NotBlank String severity, // LOW | MEDIUM | HIGH | CRITICAL
            @NotBlank String failAction, // BLOCK | ROUTE_TO_APPROVAL | ALERT | OPEN_EXCEPTION
            Boolean global
    ) {}

    public record ControlDefinitionResponse(
            UUID id,
            UUID orgId,
            boolean isGlobal,
            String code,
            String name,
            int version,
            String controlType,
            UUID processDefId,
            String stepKey,
            String triggerPoint,
            JsonNode rule,
            String severity,
            String failAction,
            boolean isActive,
            OffsetDateTime createdAt
    ) {}

    public record ControlEvaluationResponse(
            UUID id,
            UUID controlDefId,
            String controlCode,
            String controlName,
            int controlVersion,
            String ruleType,
            UUID processId,
            UUID hopId,
            String outcome,
            JsonNode evidence,
            OffsetDateTime evaluatedAt
    ) {}

    public record BulkIngestRequest(
            @NotEmpty @Size(max = 500) List<IngestEventItem> events
    ) {}

    public record IngestEventItem(
            @NotBlank String idempotencyKey,
            @NotBlank String processDefCode,
            String externalId,
            UUID parentProcessId,
            UUID parentHopId,
            String stepKey,
            @NotBlank String action,
            String status,
            String ownerId,
            String handoffTo,
            OffsetDateTime occurredAt,
            JsonNode payload,
            String parentProcessDefCode,
            String parentExternalId
    ) {}

    public record IngestAcceptedResponse(
            UUID batchId,
            int acceptedCount,
            String status
    ) {}

    public record AuditIngestRequest(
            String idempotencyKey,
            @NotBlank String action,
            @NotBlank String entityType,
            @NotBlank String entityId,
            String actorId,
            String actorType,
            List<String> actorRoles,
            UUID processId,
            UUID rootProcessId,
            UUID parentProcessId,
            UUID hopId,
            String correlationId,
            String requestId,
            String reasonCode,
            UUID controlId,
            String outcome,
            JsonNode before,
            JsonNode after,
            String processDefCode,
            String externalId
    ) {
        public AuditIngestRequest(
                String idempotencyKey,
                String action,
                String entityType,
                String entityId,
                String actorId,
                String actorType,
                List<String> actorRoles,
                UUID processId,
                UUID rootProcessId,
                UUID parentProcessId,
                UUID hopId,
                String correlationId,
                String requestId,
                String reasonCode,
                UUID controlId,
                String outcome,
                JsonNode before,
                JsonNode after
        ) {
            this(
                    idempotencyKey, action, entityType, entityId,
                    actorId, actorType, actorRoles,
                    processId, rootProcessId, parentProcessId, hopId,
                    correlationId, requestId, reasonCode, controlId,
                    outcome, before, after,
                    null, null
            );
        }
    }

    public record AuditIngestResponse(
            UUID id,
            UUID orgId,
            String action,
            String entityType,
            String entityId,
            String outcome,
            OffsetDateTime occurredAt
    ) {}
}
