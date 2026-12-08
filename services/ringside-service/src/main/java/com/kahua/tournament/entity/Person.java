package com.kahua.tournament.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "persons", schema = "tournament")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Person {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "source_submission_id")
    private UUID sourceSubmissionId;

    @Column(name = "school_id")
    private UUID schoolId;

    @Column(name = "rank_id")
    private UUID rankId;

    @Column(name = "gender_item_id")
    private UUID genderItemId;

    @Column(name = "first_name", nullable = false)
    private String firstName;

    @Column(name = "last_name", nullable = false)
    private String lastName;

    private String email;

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    private Double weight;

    private Double height;

    @Column(name = "membership_id")
    private String membershipId;

    @Column(length = 100)
    private String city;

    @Column(length = 64)
    private String state;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "custom_attributes_json", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private JsonNode customAttributesJson = JsonNodeFactory.instance.objectNode();

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @Column(name = "info_changed_ack_at_utc")
    private Instant infoChangedAckAtUtc;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAtUtc = Instant.now();

    @Column(name = "updated_at_utc", nullable = false)
    @Builder.Default
    private Instant updatedAtUtc = Instant.now();
}
