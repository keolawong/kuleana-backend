package com.kahua.registration.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "registration_tracking_events", schema = "registration")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationTrackingEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "form_id")
    private UUID formId;

    @Column(name = "form_version_id")
    private UUID formVersionId;

    @Column(name = "submission_id")
    private UUID submissionId;

    @Column(name = "session_id", length = 128)
    private String sessionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 32)
    private TrackingCategory category;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 16)
    private TrackingSource source;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "step_id", length = 64)
    private String stepId;

    @Column(name = "entity_type", length = 64)
    private String entityType;

    @Column(name = "entity_id", length = 128)
    private String entityId;

    @Column(name = "actor_user_id", length = 255)
    private String actorUserId;

    @Column(name = "actor_role", length = 64)
    private String actorRole;

    @Column(name = "duration_ms")
    private Integer durationMs;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    @Builder.Default
    private TrackingStatus status = TrackingStatus.SUCCESS;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_json")
    private JsonNode beforeJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_json")
    private JsonNode afterJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata_json", nullable = false)
    @Builder.Default
    private JsonNode metadataJson = JsonNodeFactory.instance.objectNode();

    @Column(name = "client_timestamp_utc")
    private OffsetDateTime clientTimestampUtc;

    @Column(name = "occurred_at_utc", nullable = false)
    private OffsetDateTime occurredAtUtc;

    @PrePersist
    protected void onCreate() {
        if (occurredAtUtc == null) {
            occurredAtUtc = OffsetDateTime.now();
        }
        if (status == null) {
            status = TrackingStatus.SUCCESS;
        }
        if (metadataJson == null) {
            metadataJson = JsonNodeFactory.instance.objectNode();
        }
    }
}
