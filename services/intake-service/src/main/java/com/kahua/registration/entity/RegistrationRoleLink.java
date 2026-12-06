package com.kahua.registration.entity;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(
    name = "registration_role_links",
    schema = "registration",
    uniqueConstraints = @UniqueConstraint(
        name = "uq_registration_role_links_form_code",
        columnNames = {"form_id", "link_code"}
    )
)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationRoleLink {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "form_id", nullable = false)
    private RegistrationForm form;

    @Column(name = "link_code", nullable = false, length = 64)
    private String linkCode;

    @Column(nullable = false, length = 255)
    private String label;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "role_ids_json", nullable = false)
    private JsonNode roleIdsJson;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    private OffsetDateTime createdAtUtc;

    @PrePersist
    protected void onCreate() {
        if (createdAtUtc == null) createdAtUtc = OffsetDateTime.now();
        if (isActive == null) isActive = true;
        if (roleIdsJson == null) roleIdsJson = JsonNodeFactory.instance.arrayNode();
    }
}
