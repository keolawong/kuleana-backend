package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "modules", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TournamentModule {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "tournament_id", nullable = false)
    private UUID tournamentId;

    @Column(name = "event_config_id")
    private UUID eventConfigId;

    @Column(name = "collection_item_id")
    private UUID collectionItemId;

    @Column(nullable = false)
    private String name;

    @Column(name = "display_name")
    private String displayName;

    @Column(name = "bracket_type", nullable = false, length = 50)
    @Builder.Default
    private String bracketType = "SINGLE_ELIMINATION";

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
