package com.kahua.registration.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(
    name = "registration_user_roles",
    schema = "registration",
    uniqueConstraints = @UniqueConstraint(
        name = "uq_registration_user_roles_account_role",
        columnNames = {"account_user_id", "role_id"}
    )
)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationUserRole {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "external_event_id", nullable = false, length = 255)
    private String externalEventId;

    @Column(name = "account_user_id", nullable = false, length = 255)
    private String accountUserId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "role_id", nullable = false)
    private RegistrationRole role;

    @Column(name = "assigned_by_user_id", length = 255)
    private String assignedByUserId;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    private OffsetDateTime createdAtUtc;

    @PrePersist
    protected void onCreate() {
        if (createdAtUtc == null) createdAtUtc = OffsetDateTime.now();
    }
}
