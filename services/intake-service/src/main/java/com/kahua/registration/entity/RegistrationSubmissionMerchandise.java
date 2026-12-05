package com.kahua.registration.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Table(name = "registration_submission_merchandise", schema = "registration")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationSubmissionMerchandise {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "submission_id", nullable = false)
    private RegistrationSubmission submission;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "merchandise_id", nullable = false)
    private RegistrationMerchandise merchandise;

    @Column(name = "sub_operation_id")
    private UUID subOperationId;

    @Column(name = "variant_label", length = 100)
    private String variantLabel;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "unit_price_cents", nullable = false)
    private Integer unitPriceCents;

    @Column(name = "line_total_cents", nullable = false)
    private Integer lineTotalCents;

    @Column(name = "is_taxable", nullable = false)
    @Builder.Default
    private Boolean isTaxable = true;

    @PrePersist
    protected void onCreate() {
        if (isTaxable == null) isTaxable = true;
    }
}
