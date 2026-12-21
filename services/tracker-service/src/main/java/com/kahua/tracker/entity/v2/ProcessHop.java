package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "process_hop", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProcessHop {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "process_id", nullable = false)
    private UUID processId;

    @Column(name = "process_created_at", nullable = false)
    private OffsetDateTime processCreatedAt;

    @Column(name = "root_process_id", nullable = false)
    private UUID rootProcessId;

    @Column(name = "step_def_id")
    private UUID stepDefId;

    @Column(name = "step_key", nullable = false, length = 100)
    private String stepKey;

    @Column(name = "hop_seq", nullable = false)
    private Integer hopSeq;

    @Builder.Default
    @Column(name = "attempt_no", nullable = false)
    private Short attemptNo = 1;

    @Column(nullable = false, length = 30)
    private String status; // PENDING | IN_PROGRESS | WAITING_CONTROL | COMPLETED | FAILED | SKIPPED | COMPENSATED

    @Column(name = "actor_id", length = 160)
    private String actorId;

    @Builder.Default
    @Column(name = "actor_type", nullable = false, length = 20)
    private String actorType = "USER"; // USER | SERVICE | SYSTEM

    @Column(name = "handoff_from", length = 160)
    private String handoffFrom;

    @Column(name = "handoff_to", length = 160)
    private String handoffTo;

    @Column(name = "sla_due_at")
    private OffsetDateTime slaDueAt;

    @Column(name = "started_at")
    private OffsetDateTime startedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    @Column(name = "duration_ms")
    private Long durationMs;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload_jsonb", columnDefinition = "jsonb")
    private JsonNode payloadJsonb;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "error_jsonb", columnDefinition = "jsonb")
    private JsonNode errorJsonb;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
