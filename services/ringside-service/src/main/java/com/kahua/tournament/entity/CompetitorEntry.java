package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "competitor_entries", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CompetitorEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "division_run_id", nullable = false)
    private UUID divisionRunId;

    @Column(name = "person_id")
    private UUID personId;

    @Column(name = "source_submission_id")
    private UUID sourceSubmissionId;

    @Column(name = "competitor_number")
    private Integer competitorNumber;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Column(name = "public_display_name", nullable = false)
    private String publicDisplayName;

    @Column(name = "club_or_team")
    private String clubOrTeam;

    @Column(length = 100)
    private String city;

    @Column(length = 64)
    private String state;

    @Column(nullable = false)
    @Builder.Default
    private int seed = 0;

    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "CHECKED_IN";

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();
}
