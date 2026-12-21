package com.kahua.tracker.dto.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ProcessV2Dtos {

    private ProcessV2Dtos() {}

    public record ProcessSummaryResponse(
            UUID id,
            UUID orgId,
            UUID processDefId,
            String externalId,
            UUID rootId,
            UUID parentId,
            UUID parentHopId,
            short depth,
            String path,
            String status,
            String controlState,
            String ownerId,
            String currentStepKey,
            int completedSteps,
            int totalSteps,
            int childCount,
            int failedChildCount,
            OffsetDateTime slaDueAt,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            JsonNode metadata,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    public record HopExecutionResponse(
            UUID id,
            UUID processId,
            UUID stepDefId,
            String stepKey,
            int hopSeq,
            short attemptNo,
            String status,
            String actorId,
            String actorType,
            String handoffFrom,
            String handoffTo,
            OffsetDateTime slaDueAt,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            Long durationMs,
            JsonNode payload,
            JsonNode error,
            OffsetDateTime createdAt
    ) {}

    public record ProcessTransitionRequest(
            @NotBlank String action, // START | ADVANCE | RETRY | COMPLETE | FAIL | CANCEL | SKIP
            String targetStepKey,
            String handoffTo,
            String reasonCode,
            String comment,
            String idempotencyKey,
            JsonNode payload
    ) {}

    public record ProcessOverrideRequest(
            @NotBlank String reasonCode, // CUSTOMER_ESCALATION | SYSTEM_ERROR | REGULATORY | DATA_CORRECTION | EMERGENCY
            @NotBlank @Size(min = 10, max = 2000) String reasonText,
            @NotBlank String ticketRef,
            String targetStepKey,
            Boolean emergencyBreakGlass,
            JsonNode payload
    ) {}

    public record ProcessTransitionResponse(
            UUID processId,
            String status,
            String controlState,
            String currentStepKey,
            UUID hopId,
            UUID approvalRequestId,
            String message
    ) {}

    public record SpawnChildRequest(
            @NotBlank String processDefCode,
            UUID parentHopId,
            String externalId,
            String idempotencyKey,
            String ownerId,
            JsonNode metadata
    ) {}

    public record CreateProcessDefinitionRequest(
            @NotBlank String code,
            UUID applicationId,
            Integer defaultSlaSeconds,
            JsonNode schema,
            List<StepDefRequest> steps,
            List<EdgeDefRequest> edges,
            Boolean global
    ) {}

    public record StepDefRequest(
            @NotBlank String stepKey,
            @NotBlank String name,
            @NotBlank String stepType,
            @NotNull Integer seqHint,
            Integer slaSeconds,
            JsonNode config
    ) {}

    public record EdgeDefRequest(
            @NotBlank String fromStepKey,
            @NotBlank String toStepKey,
            @NotBlank String edgeType,
            String conditionExpr
    ) {}

    public record MetricsSummaryResponse(
            long activeCount,
            long blockedControlCount,
            long slaAtRiskCount,
            long failed24hCount,
            long completed1hCount,
            List<HourlyMetricPoint> hourlyThroughput,
            OffsetDateTime updatedAt
    ) {}

    public record HourlyMetricPoint(
            OffsetDateTime bucketHour,
            long startedCount,
            long completedCount,
            long failedCount,
            double avgDurationMs
    ) {}

    public record ProcessDefinitionResponse(
            UUID id,
            UUID orgId,
            boolean isGlobal,
            UUID applicationId,
            String code,
            int version,
            String status,
            Integer defaultSlaSeconds,
            JsonNode schema,
            String createdBy,
            OffsetDateTime createdAt,
            List<StepDefResponse> steps,
            List<EdgeDefResponse> edges
    ) {}

    public record StepDefResponse(
            UUID id,
            String stepKey,
            String name,
            String stepType,
            int seqHint,
            Integer slaSeconds,
            JsonNode config
    ) {}

    public record EdgeDefResponse(
            UUID id,
            UUID fromStepId,
            UUID toStepId,
            String edgeType,
            String conditionExpr
    ) {}
}
