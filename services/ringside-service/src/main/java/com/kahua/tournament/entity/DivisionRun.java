package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "division_runs", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DivisionRun {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "tournament_id", nullable = false)
    private UUID tournamentId;

    @Column(name = "ring_id")
    private UUID ringId;

    @Column(name = "event_config_id")
    private UUID eventConfigId;

    @Column(name = "division_id")
    private UUID divisionId;

    @Column(name = "source_form_id")
    private UUID sourceFormId;

    @Column(name = "source_option_id")
    private UUID sourceOptionId;

    @Column(nullable = false)
    private String name;

    @Column(name = "display_name")
    private String displayName;

    @Column(name = "bracket_type", nullable = false, length = 50)
    @Builder.Default
    private String bracketType = "SINGLE_ELIMINATION";

    @Column(name = "is_exhibition", nullable = false)
    @Builder.Default
    private boolean isExhibition = false;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "QUEUED";

    @Column(name = "sequence_order", nullable = false)
    @Builder.Default
    private int sequenceOrder = 0;

    @Column(name = "rules_locked_at_utc")
    private Instant rulesLockedAtUtc;

    @Column(name = "declarations_locked", nullable = false)
    @Builder.Default
    private boolean declarationsLocked = false;

    @Column(name = "declarations_locked_at_utc")
    private Instant declarationsLockedAtUtc;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "locked_rules_json", columnDefinition = "jsonb")
    private JsonNode lockedRulesJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rule_overrides_json", columnDefinition = "jsonb")
    private JsonNode ruleOverridesJson;

    @Column(name = "is_customized", nullable = false)
    @Builder.Default
    private boolean isCustomized = false;

    @Column(name = "customized_at_utc")
    private Instant customizedAtUtc;

    @Column(name = "customized_by")
    private UUID customizedBy;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "reseed_notice_json", columnDefinition = "jsonb")
    private JsonNode reseedNoticeJson;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();

    @Column(name = "updated_at_utc", nullable = false)
    @Builder.Default
    private Instant updatedAtUtc = Instant.now();
}
