package com.kahua.tracker.entity.v2;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "audit_checkpoint", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditCheckpoint {

    @Id
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "from_seq", nullable = false)
    private Long fromSeq;

    @Column(name = "to_seq", nullable = false)
    private Long toSeq;

    @Builder.Default
    @Column(name = "event_count", nullable = false)
    private Integer eventCount = 0;

    @Column(name = "merkle_root", nullable = false)
    private byte[] merkleRoot;

    @Column(name = "signature")
    private byte[] signature;

    @Column(name = "gcs_uri", length = 500)
    private String gcsUri;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
