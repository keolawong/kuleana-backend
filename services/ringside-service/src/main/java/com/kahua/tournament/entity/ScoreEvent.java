package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "score_events", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScoreEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "tournament_id", nullable = false)
    private UUID tournamentId;

    @Column(name = "ring_id")
    private UUID ringId;

    @Column(name = "match_id")
    private UUID matchId;

    @Column(name = "seq_no", nullable = false)
    private long seqNo;

    @Column(name = "event_type", nullable = false, length = 48)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload_json", columnDefinition = "jsonb", nullable = false)
    private JsonNode payloadJson;

    @Column(name = "reason_code", length = 64)
    private String reasonCode;

    @Column(name = "idempotency_key", nullable = false, unique = true)
    private UUID idempotencyKey;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();

    @Column(name = "cloud_synced_at_utc")
    private Instant cloudSyncedAtUtc;
}
