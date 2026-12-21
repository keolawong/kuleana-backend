package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "control_definition", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ControlDefinition {

    @Id
    private UUID id;

    @Column(name = "org_id")
    private UUID orgId; // NULL = global shared control (SUPERADMIN-managed)

    @Column(nullable = false, length = 120)
    private String code;

    @Builder.Default
    @Column(nullable = false, length = 200)
    private String name = "";

    @Column(nullable = false)
    private Integer version;

    @Column(name = "control_type", nullable = false, length = 30)
    private String controlType; // PREVENTATIVE | DETECTIVE

    @Column(name = "process_def_id")
    private UUID processDefId;

    @Column(name = "step_key", length = 100)
    private String stepKey;

    @Column(name = "trigger_point", nullable = false, length = 40)
    private String triggerPoint; // PRE_TRANSITION | POST_TRANSITION | SCHEDULED

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rule_jsonb", columnDefinition = "jsonb")
    private JsonNode ruleJsonb;

    @Column(nullable = false, length = 20)
    private String severity; // LOW | MEDIUM | HIGH | CRITICAL

    @Column(name = "fail_action", nullable = false, length = 30)
    private String failAction; // BLOCK | ROUTE_TO_APPROVAL | ALERT | OPEN_EXCEPTION

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
