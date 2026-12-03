package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "person_roles", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PersonRole {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "person_id", nullable = false)
    private UUID personId;

    @Column(name = "tournament_id", nullable = false)
    private UUID tournamentId;

    @Column(name = "role_id", nullable = false)
    private UUID roleId;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();
}
