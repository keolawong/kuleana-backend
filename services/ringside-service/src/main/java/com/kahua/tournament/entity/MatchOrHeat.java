package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "matches_or_heats", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MatchOrHeat {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "division_run_id", nullable = false)
    private UUID divisionRunId;

    @Column(name = "round_number", nullable = false)
    @Builder.Default
    private int roundNumber = 1;

    @Column(name = "position_in_round", nullable = false)
    @Builder.Default
    private int positionInRound = 1;

    @Column(name = "next_match_id")
    private UUID nextMatchId;

    @Column(name = "loser_next_match_id")
    private UUID loserNextMatchId;

    @Column(name = "parent_match_1_id")
    private UUID parentMatch1Id;

    @Column(name = "parent_match_2_id")
    private UUID parentMatch2Id;

    @Column(name = "competitor_1_person_id")
    private UUID competitor1PersonId;

    @Column(name = "competitor_2_person_id")
    private UUID competitor2PersonId;

    @Column(name = "winner_person_id")
    private UUID winnerPersonId;

    @Column(name = "match_order", nullable = false)
    @Builder.Default
    private int matchOrder = 0;

    @Column(name = "match_identifier", length = 50)
    private String matchIdentifier;

    @Column(name = "bracket_section", length = 32)
    private String bracketSection;

    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "PENDING";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "participants_json", columnDefinition = "jsonb", nullable = false)
    private JsonNode participantsJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "clock_state_json", columnDefinition = "jsonb", nullable = false)
    private JsonNode clockStateJson;

    @Version
    @Column(name = "state_version", nullable = false)
    @Builder.Default
    private long stateVersion = 0L;

    @Column(name = "updated_at_utc", nullable = false)
    @Builder.Default
    private Instant updatedAtUtc = Instant.now();
}
