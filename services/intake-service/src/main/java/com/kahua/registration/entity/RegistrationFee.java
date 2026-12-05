package com.kahua.registration.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Table(name = "registration_fees", schema = "registration")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationFee {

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
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "fee_type", nullable = false, length = 16)
    private FeeType feeType;

    @Column(name = "amount_cents", nullable = false)
    @Builder.Default
    private Integer amountCents = 0;

    @Column(name = "percentage_bps", nullable = false)
    @Builder.Default
    private Integer percentageBps = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "apply_scope", nullable = false, length = 32)
    @Builder.Default
    private FeeApplyScope applyScope = FeeApplyScope.PER_ORDER;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private Integer sortOrder = 0;

    @PrePersist
    protected void onCreate() {
        if (amountCents == null) amountCents = 0;
        if (percentageBps == null) percentageBps = 0;
        if (applyScope == null) applyScope = FeeApplyScope.PER_ORDER;
        if (isActive == null) isActive = true;
        if (sortOrder == null) sortOrder = 0;
    }
}
