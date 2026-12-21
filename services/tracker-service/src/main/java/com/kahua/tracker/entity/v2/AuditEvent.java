package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "audit_event", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditEvent {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "seq")
    private Long seq;

    @Column(name = "occurred_at", nullable = false)
    private OffsetDateTime occurredAt;

    @Column(name = "actor_id", nullable = false, length = 160)
    private String actorId;

    @Column(name = "actor_type", nullable = false, length = 20)
    private String actorType;

    @Column(name = "actor_roles", columnDefinition = "text[]")
    private String[] actorRoles;

    @Column(nullable = false, length = 80)
    private String action;

    @Column(name = "entity_type", nullable = false, length = 80)
    private String entityType;

    @Column(name = "entity_id", nullable = false, length = 160)
    private String entityId;

    @Column(name = "process_id")
    private UUID processId;

    @Column(name = "root_process_id")
    private UUID rootProcessId;

    @Column(name = "parent_process_id")
    private UUID parentProcessId;

    @Column(name = "hop_id")
    private UUID hopId;

    @Column(name = "correlation_id", length = 160)
    private String correlationId;

    @Column(name = "request_id", length = 160)
    private String requestId;

    @Column(name = "reason_code", length = 80)
    private String reasonCode;

    @Column(name = "control_id")
    private UUID controlId;

    @Column(nullable = false, length = 30)
    private String outcome; // ALLOWED | DENIED | BREACH

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_jsonb", columnDefinition = "jsonb")
    private JsonNode beforeJsonb;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_jsonb", columnDefinition = "jsonb")
    private JsonNode afterJsonb;

    @Column(name = "prev_hash")
    private byte[] prevHash;

    @Column(name = "hash")
    private byte[] hash;

    @Column(name = "sealed_at")
    private OffsetDateTime sealedAt;
}
