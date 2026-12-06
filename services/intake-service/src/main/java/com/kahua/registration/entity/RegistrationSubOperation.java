package com.kahua.registration.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "registration_sub_operations", schema = "registration")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationSubOperation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "form_version_id", nullable = false)
    private RegistrationFormVersion formVersion;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "is_default", nullable = false)
    @Builder.Default
    private Boolean isDefault = false;

    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private Integer sortOrder = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "pay_structure_type", nullable = false, length = 32)
    @Builder.Default
    private PayStructureType payStructureType = PayStructureType.FREE;

    @Column(name = "flat_fee_cents", nullable = false)
    @Builder.Default
    private Integer flatFeeCents = 0;

    @Column(name = "per_event_fee_cents", nullable = false)
    @Builder.Default
    private Integer perEventFeeCents = 0;

    @Column(name = "first_event_fee_cents", nullable = false)
    @Builder.Default
    private Integer firstEventFeeCents = 0;

    @Column(name = "additional_event_fee_cents", nullable = false)
    @Builder.Default
    private Integer additionalEventFeeCents = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        OffsetDateTime now = OffsetDateTime.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (isDefault == null) isDefault = false;
        if (sortOrder == null) sortOrder = 0;
        if (payStructureType == null) payStructureType = PayStructureType.FREE;
        if (flatFeeCents == null) flatFeeCents = 0;
        if (perEventFeeCents == null) perEventFeeCents = 0;
        if (firstEventFeeCents == null) firstEventFeeCents = 0;
        if (additionalEventFeeCents == null) additionalEventFeeCents = 0;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = OffsetDateTime.now();
    }
}
