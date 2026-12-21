package com.kahua.tracker.entity.v2;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Table(name = "process_step_edge", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProcessStepEdge {

    @Id
    private UUID id;

    @Column(name = "process_def_id", nullable = false)
    private UUID processDefId;

    @Column(name = "from_step_id", nullable = false)
    private UUID fromStepId;

    @Column(name = "to_step_id", nullable = false)
    private UUID toStepId;

    @Column(name = "edge_type", nullable = false, length = 30)
    private String edgeType; // SEQUENCE | BRANCH | PARALLEL_JOIN | LOOP

    @Column(name = "condition_expr", length = 500)
    private String conditionExpr;
}
