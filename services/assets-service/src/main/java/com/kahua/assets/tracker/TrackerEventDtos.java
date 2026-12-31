package com.kahua.assets.tracker;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Zero-PII ingestion DTOs matching tracker-service's internal ingest contract:
 * <ul>
 *   <li>{@code POST /api/internal/ingest/events} → {@link IngestEventItem}</li>
 *   <li>{@code POST /api/internal/ingest/events/bulk} → {@link BulkIngestRequest} (max 500 items/req)</li>
 *   <li>{@code POST /api/internal/ingest/audit} → {@link AuditIngestRequest}</li>
 * </ul>
 */
public final class TrackerEventDtos {

    private TrackerEventDtos() {}

    public record BulkIngestRequest(List<IngestEventItem> events) {}

    public record IngestEventItem(
            String idempotencyKey,
            String processDefCode,
            String externalId,
            UUID parentProcessId,
            UUID parentHopId,
            String stepKey,
            String action,
            String status,
            String ownerId,
            String handoffTo,
            OffsetDateTime occurredAt,
            Map<String, Object> payload,
            String parentProcessDefCode,
            String parentExternalId
    ) {}

    public record AuditIngestRequest(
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
            Map<String, Object> before,
            Map<String, Object> after
    ) {}
}
