package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "process_instance", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProcessInstance {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "process_def_id", nullable = false)
    private UUID processDefId;

    @Builder.Default
    @Column(name = "definition_version", nullable = false)
    private Integer definitionVersion = 1;

    @Builder.Default
    @Column(name = "process_type", nullable = false, length = 80)
    private String processType = "GENERIC";

    @Column(name = "external_id", length = 160)
    private String externalId;

    @Column(name = "idempotency_key", length = 200)
    private String idempotencyKey;

    @Column(name = "root_process_id", nullable = false)
    private UUID rootProcessId;

    @Column(name = "parent_process_id")
    private UUID parentProcessId;

    @Column(name = "parent_process_created_at")
    private OffsetDateTime parentProcessCreatedAt;

    @Column(name = "parent_hop_id")
    private UUID parentHopId;

    @Builder.Default
    @Column(nullable = false)
    private Short depth = 0;

    @Column(nullable = false, columnDefinition = "ltree")
    @ColumnTransformer(write = "CAST(? AS ltree)")
    private String path;

    @Column(nullable = false, length = 40)
    private String status; // CREATED | RUNNING | BLOCKED_ON_CONTROL | WAITING_ON_CHILDREN | COMPLETED | FAILED | CANCELLED

    @Builder.Default
    @Column(name = "control_state", nullable = false, length = 30)
    private String controlState = "CLEAR"; // CLEAR | PENDING_APPROVAL | BLOCKED | WAIVED | BREACHED

    @Column(name = "owner_id", length = 160)
    private String ownerId;

    @Column(name = "current_step_key", length = 100)
    private String currentStepKey;

    @Builder.Default
    @Column(name = "completed_steps", nullable = false)
    private Integer completedSteps = 0;

    @Builder.Default
    @Column(name = "total_steps", nullable = false)
    private Integer totalSteps = 0;

    @Builder.Default
    @Column(name = "child_count", nullable = false)
    private Integer childCount = 0;

    @Builder.Default
    @Column(name = "failed_child_count", nullable = false)
    private Integer failedChildCount = 0;

    @Column(name = "sla_due_at")
    private OffsetDateTime slaDueAt;

    @Column(name = "started_at")
    private OffsetDateTime startedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata_jsonb", columnDefinition = "jsonb")
    private JsonNode metadataJsonb;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
