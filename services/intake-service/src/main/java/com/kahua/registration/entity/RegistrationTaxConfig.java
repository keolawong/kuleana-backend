package com.kahua.registration.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Table(name = "registration_tax_configs", schema = "registration")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationTaxConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "form_version_id", nullable = false, unique = true)
    private RegistrationFormVersion formVersion;

    @Column(name = "events_tax_enabled", nullable = false)
    @Builder.Default
    private Boolean eventsTaxEnabled = false;

    @Column(name = "events_tax_bps", nullable = false)
    @Builder.Default
    private Integer eventsTaxBps = 0;

    @Column(name = "events_tax_label", length = 100)
    private String eventsTaxLabel;

    @Column(name = "merch_tax_enabled", nullable = false)
    @Builder.Default
    private Boolean merchTaxEnabled = false;

    @Column(name = "merch_tax_bps", nullable = false)
    @Builder.Default
    private Integer merchTaxBps = 0;

    @Column(name = "merch_tax_label", length = 100)
    private String merchTaxLabel;

    @PrePersist
    protected void onCreate() {
        if (eventsTaxEnabled == null) eventsTaxEnabled = false;
        if (eventsTaxBps == null) eventsTaxBps = 0;
        if (merchTaxEnabled == null) merchTaxEnabled = false;
        if (merchTaxBps == null) merchTaxBps = 0;
    }
}
