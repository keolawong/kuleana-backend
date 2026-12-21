package com.kahua.tracker.entity.v2;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "approval_request", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ApprovalRequest {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "process_id", nullable = false)
    private UUID processId;

    @Column(name = "process_created_at")
    private OffsetDateTime processCreatedAt;

    @Column(name = "hop_id")
    private UUID hopId;

    @Column(name = "control_eval_id")
    private UUID controlEvalId;

    @Builder.Default
    @Column(name = "request_type", nullable = false, length = 40)
    private String requestType = "CONTROL_GATE"; // CONTROL_GATE | OVERRIDE | CONFIG_CHANGE

    @Column(name = "requested_by", nullable = false, length = 160)
    private String requestedBy;

    @Builder.Default
    @Column(name = "required_approvals", nullable = false)
    private Integer requiredApprovals = 1;

    @Builder.Default
    @Column(name = "approvals_received", nullable = false)
    private Integer approvalsReceived = 0;

    @Column(name = "ticket_ref", length = 120)
    private String ticketRef;

    @Column(name = "payload_hash", nullable = false)
    private byte[] payloadHash;

    @Column(nullable = false, length = 30)
    private String status; // PENDING | APPROVED | REJECTED | EXPIRED

    @Column(name = "reason_code", length = 80)
    private String reasonCode;

    @Column(name = "reason_text", length = 2000)
    private String reasonText;

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
