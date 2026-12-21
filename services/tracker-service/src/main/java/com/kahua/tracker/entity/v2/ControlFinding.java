package com.kahua.tracker.entity.v2;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "control_finding", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ControlFinding {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "control_def_id")
    private UUID controlDefId;

    @Column(name = "process_id")
    private UUID processId;

    @Column(name = "hop_id")
    private UUID hopId;

    @Column(nullable = false, length = 20)
    private String severity; // LOW | MEDIUM | HIGH | CRITICAL

    @Column(nullable = false, length = 30)
    private String status; // OPEN | ACKNOWLEDGED | RESOLVED | FALSE_POSITIVE

    @Builder.Default
    @Column(nullable = false, length = 500)
    private String summary = "";

    @Column(name = "owner_id", length = 160)
    private String ownerId;

    @Column(name = "due_at")
    private OffsetDateTime dueAt;

    @Column(name = "resolved_at")
    private OffsetDateTime resolvedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
