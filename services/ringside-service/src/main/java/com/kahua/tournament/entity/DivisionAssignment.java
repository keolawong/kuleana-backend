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
@Table(
    name = "division_assignments",
    schema = "tournament",
    uniqueConstraints = @UniqueConstraint(
        name = "uq_division_assignments_org_tourn_mod_person",
        columnNames = {"org_id", "tournament_id", "module_id", "person_id"}
    )
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DivisionAssignment {

    public static final String STATUS_ASSIGNED = "ASSIGNED";
    public static final String STATUS_MANUAL_OVERRIDE = "MANUAL_OVERRIDE";
    public static final String STATUS_UNMATCHED = "UNMATCHED";
    public static final String STATUS_CONFLICT = "CONFLICT";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "tournament_id", nullable = false)
    private UUID tournamentId;

    @Column(name = "module_id", nullable = false)
    private UUID moduleId;

    @Column(name = "person_id", nullable = false)
    private UUID personId;

    @Column(name = "division_id")
    private UUID divisionId;

    @Column(nullable = false, length = 32)
    private String status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "candidate_division_ids_json", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private JsonNode candidateDivisionIdsJson = JsonNodeFactory.instance.arrayNode();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "missing_fields_json", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private JsonNode missingFieldsJson = JsonNodeFactory.instance.arrayNode();

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Column(name = "assigned_by")
    private UUID assignedBy;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();

    @Column(name = "updated_at_utc", nullable = false)
    @Builder.Default
    private Instant updatedAtUtc = Instant.now();
}
