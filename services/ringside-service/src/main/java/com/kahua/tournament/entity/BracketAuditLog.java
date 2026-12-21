package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "bracket_audit_log", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BracketAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "tournament_id", nullable = false)
    private UUID tournamentId;

    @Column(name = "division_run_id", nullable = false)
    private UUID divisionRunId;

    @Column(name = "action_type", nullable = false, length = 48)
    private String actionType;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "source_submission_id")
    private UUID sourceSubmissionId;

    @Column(name = "was_customized", nullable = false)
    @Builder.Default
    private boolean wasCustomized = false;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_snapshot_json", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private JsonNode beforeSnapshotJson = JsonNodeFactory.instance.objectNode();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_snapshot_json", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private JsonNode afterSnapshotJson = JsonNodeFactory.instance.objectNode();

    @Column(name = "reason_code", length = 64)
    private String reasonCode;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();
}
