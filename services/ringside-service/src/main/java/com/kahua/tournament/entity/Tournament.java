package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "tournaments", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Tournament {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(nullable = false)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(length = 255)
    private String location;

    @Column(name = "default_match_duration_in_minutes", nullable = false)
    @Builder.Default
    private int defaultMatchDurationInMinutes = 4;

    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "DRAFT";

    @Column(name = "write_lease_holder", length = 128)
    private String writeLeaseHolder;

    @Column(name = "starts_at_utc")
    private Instant startsAtUtc;

    @Column(name = "ends_at_utc")
    private Instant endsAtUtc;

    @Column(name = "operation_id")
    private UUID operationId;

    @Column(name = "source_form_id")
    private UUID sourceFormId;

    @Column(name = "event_timezone", nullable = false, length = 100)
    @Builder.Default
    private String eventTimezone = "America/Denver";

    @Column(name = "age_cutoff_strategy", nullable = false, length = 32)
    @Builder.Default
    private String ageCutoffStrategy = "EVENT_START_DATE";

    @Column(name = "age_cutoff_date")
    private LocalDate ageCutoffDate;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "settings_json", columnDefinition = "jsonb", nullable = false)
    private JsonNode settingsJson;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();

    @Column(name = "updated_at_utc", nullable = false)
    @Builder.Default
    private Instant updatedAtUtc = Instant.now();
}
