package com.kahua.tracker.entity.v2;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "approval_decision", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ApprovalDecision {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "approval_request_id", nullable = false)
    private UUID approvalRequestId;

    @Column(name = "approver_id", nullable = false, length = 160)
    private String approverId;

    @Column(nullable = false, length = 20)
    private String decision; // APPROVE | REJECT

    @Column(length = 2000)
    private String comment;

    @Column(name = "decided_at", nullable = false, updatable = false)
    private OffsetDateTime decidedAt;
}
