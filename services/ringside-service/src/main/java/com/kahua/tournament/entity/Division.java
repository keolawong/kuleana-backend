package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "divisions", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Division {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "module_id", nullable = false)
    private UUID moduleId;

    @Column(name = "rank_group_id")
    private UUID rankGroupId;

    @Column(name = "gender_item_id")
    private UUID genderItemId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "criteria_json", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private JsonNode criteriaJson = JsonNodeFactory.instance.objectNode();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rule_overrides_json", columnDefinition = "jsonb")
    private JsonNode ruleOverridesJson;

    @Column(nullable = false)
    private String name;

    @Column(name = "display_name")
    private String displayName;

    @Column(name = "min_age")
    private Integer minAge;

    @Column(name = "max_age")
    private Integer maxAge;

    @Column(name = "min_height", precision = 5, scale = 2)
    private BigDecimal minHeight;

    @Column(name = "max_height", precision = 5, scale = 2)
    private BigDecimal maxHeight;

    @Column(name = "min_weight", precision = 5, scale = 2)
    private BigDecimal minWeight;

    @Column(name = "max_weight", precision = 5, scale = 2)
    private BigDecimal maxWeight;

    private Integer pss;

    private Integer hogu;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();

    @Column(name = "updated_at_utc", nullable = false)
    @Builder.Default
    private Instant updatedAtUtc = Instant.now();
}
