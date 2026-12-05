package com.kahua.registration.entity;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

@Entity
@Table(name = "registration_jobs", schema = "registration")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationJob {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "form_version_id", nullable = false)
    private RegistrationFormVersion formVersion;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sub_operation_id")
    private RegistrationSubOperation subOperation;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(length = 255)
    private String location;

    @Column(columnDefinition = "TEXT")
    private String requirements;

    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private Integer sortOrder = 0;

    @Column(name = "external_job_ref", length = 255)
    private String externalJobRef;

    @Column(name = "min_age")
    private Integer minAge;

    @Column(name = "max_age")
    private Integer maxAge;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ranks_json", nullable = false)
    private JsonNode ranksJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rank_classes_json", nullable = false)
    private JsonNode rankClassesJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rank_categories_json", nullable = false)
    private JsonNode rankCategoriesJson;

    @Column(name = "rank_selection_mode", nullable = false, length = 32)
    @Builder.Default
    private String rankSelectionMode = "CATEGORIES";

    @PrePersist
    protected void onCreate() {
        if (sortOrder == null) sortOrder = 0;
        if (ranksJson == null) ranksJson = JsonNodeFactory.instance.arrayNode();
        if (rankClassesJson == null) rankClassesJson = JsonNodeFactory.instance.arrayNode();
        if (rankCategoriesJson == null) rankCategoriesJson = JsonNodeFactory.instance.arrayNode();
        if (rankSelectionMode == null || rankSelectionMode.isBlank()) rankSelectionMode = "CATEGORIES";
    }
}
