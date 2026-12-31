package com.kuleanasystems.auth.tracker;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Canonical zero-PII DTOs for emitting lifecycle hops and audit-only events
 * from {@code auth-service} to {@code tracker-service} per
 * {@code tracker_event_policy_v1.0.0.md}.
 */
public final class TrackerEventDtos {

    public static final String SOURCE_SERVICE = "auth-service";
    public static final String USER_LIFECYCLE = "USER_LIFECYCLE";
    public static final String PASSWORD_RESET_LIFECYCLE = "PASSWORD_RESET_LIFECYCLE";
    public static final String ORGANIZATION_LIFECYCLE = "ORGANIZATION_LIFECYCLE";
    public static final String USER_ACCESS_LIFECYCLE = "USER_ACCESS_LIFECYCLE";

    private TrackerEventDtos() {}

    /**
     * Wire contract matching {@code tracker-service}'s {@code IngestEventItem}
     * posted to {@code POST /api/internal/ingest/events}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProcessHopEvent(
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
            CanonicalPayload payload,
            String parentProcessDefCode,
            String parentExternalId
    ) {}

    /**
     * Wire contract for point-in-time audit-only events posted to
     * {@code POST /api/internal/ingest/audit}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AuditOnlyEvent(
            String idempotencyKey,
            String action,
            String entityType,
            String entityId,
            String actorId,
            String actorType,
            String outcome,
            String reasonCode,
            OffsetDateTime occurredAt,
            Map<String, Object> before,
            Map<String, Object> after,
            CanonicalPayload metadata,
            String processDefCode,
            String externalId
    ) {}

    /**
     * Canonical Who / What / When / Delta / Why structure.
     * Callers must populate only opaque IDs (userId, groupId, orgId) and
     * non-PII structural diffs.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CanonicalPayload(
            Who who,
            What what,
            When when,
            Delta delta,
            Why why
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Who(
            String actorId,
            String actorType,
            List<String> actorRoles,
            String onBehalfOf
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record What(
            String sourceService,
            String entityType,
            String entityId,
            String summary
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record When(
            OffsetDateTime occurredAt
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Delta(
            List<String> changedFields,
            Map<String, Object> before,
            Map<String, Object> after
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Why(
            String reasonCode,
            String correlationId,
            String referenceId
    ) {}
}
