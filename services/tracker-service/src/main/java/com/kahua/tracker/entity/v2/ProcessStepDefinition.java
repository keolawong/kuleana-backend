package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

@Entity
@Table(name = "process_step_definition", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProcessStepDefinition {

    @Id
    private UUID id;

    @Column(name = "process_def_id", nullable = false)
    private UUID processDefId;

    @Column(name = "step_key", nullable = false, length = 100)
    private String stepKey;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(name = "step_type", nullable = false, length = 30)
    private String stepType; // TASK | GATE | SUBPROCESS | SYSTEM

    @Column(name = "seq_hint", nullable = false)
    private Integer seqHint;

    @Column(name = "sla_seconds")
    private Integer slaSeconds;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "config_jsonb", columnDefinition = "jsonb")
    private JsonNode configJsonb;
}
