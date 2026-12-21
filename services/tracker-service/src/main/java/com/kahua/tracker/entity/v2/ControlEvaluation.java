package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "control_evaluation", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ControlEvaluation {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "control_def_id", nullable = false)
    private UUID controlDefId;

    @Builder.Default
    @Column(name = "control_version", nullable = false)
    private Integer controlVersion = 1;

    @Column(name = "process_id", nullable = false)
    private UUID processId;

    @Column(name = "hop_id")
    private UUID hopId;

    @Column(nullable = false, length = 20)
    private String outcome; // PASS | FAIL | SKIP | WAIVED

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence_jsonb", columnDefinition = "jsonb")
    private JsonNode evidenceJsonb;

    @Column(name = "evaluated_at", nullable = false, updatable = false)
    private OffsetDateTime evaluatedAt;
}
