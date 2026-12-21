package com.kahua.registration.entity;

import com.kahua.registration.dto.RankCategoryDto;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(
    name = "registration_forms",
    schema = "registration",
    uniqueConstraints = @UniqueConstraint(name = "uq_registration_forms_org_slug", columnNames = {"org_id", "slug"})
)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationForm {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(nullable = false, length = 150)
    private String slug;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "details_html", columnDefinition = "TEXT")
    private String detailsHtml;

    @Enumerated(EnumType.STRING)
    @Column(name = "form_mode", nullable = false, length = 40)
    private FormMode formMode;

    @Column(name = "external_event_id", length = 255)
    private String externalEventId;

    @Column(name = "tournament_id")
    private UUID tournamentId;

    @Column(name = "event_timezone", nullable = false, length = 100)
    @Builder.Default
    private String eventTimezone = "America/Denver";

    @Column(name = "go_live_at_utc")
    private OffsetDateTime goLiveAtUtc;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ranks_json", nullable = false)
    @Builder.Default
    private List<String> ranksJson = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rank_categories_json", nullable = false)
    @Builder.Default
    private List<RankCategoryDto> rankCategoriesJson = new ArrayList<>();

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    private OffsetDateTime createdAtUtc;

    @Column(name = "updated_at_utc", nullable = false)
    private OffsetDateTime updatedAtUtc;

    @Transient
    private Integer publishedVersion;

    @Transient
    private Boolean hasDraft;

    @Transient
    private Long submissionCount;

    @PrePersist
    protected void onCreate() {
        OffsetDateTime now = OffsetDateTime.now();
        if (createdAtUtc == null) createdAtUtc = now;
        if (updatedAtUtc == null) updatedAtUtc = now;
        if (isActive == null) isActive = true;
        if (eventTimezone == null || eventTimezone.isBlank()) eventTimezone = "America/Denver";
        if (ranksJson == null) ranksJson = new ArrayList<>();
        if (rankCategoriesJson == null) rankCategoriesJson = new ArrayList<>();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAtUtc = OffsetDateTime.now();
    }
}
