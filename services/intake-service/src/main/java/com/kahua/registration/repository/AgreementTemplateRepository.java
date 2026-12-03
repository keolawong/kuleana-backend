package com.kahua.registration.repository;

import com.kahua.registration.entity.AgreementTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgreementTemplateRepository extends JpaRepository<AgreementTemplate, UUID> {
    List<AgreementTemplate> findByOrgIdAndIsActiveTrueOrderByTemplateKeyAscVersionDesc(UUID orgId);
    List<AgreementTemplate> findByOrgIdOrderByTemplateKeyAscVersionDesc(UUID orgId);
    Optional<AgreementTemplate> findTopByOrgIdAndTemplateKeyOrderByVersionDesc(UUID orgId, String templateKey);

    List<AgreementTemplate> findByOrgIdAndFormIdIsNullAndIsActiveTrueOrderByTemplateKeyAscVersionDesc(UUID orgId);
    List<AgreementTemplate> findByOrgIdAndFormIdAndIsActiveTrueOrderByTemplateKeyAscVersionDesc(UUID orgId, UUID formId);
    List<AgreementTemplate> findByOrgIdAndFormIdOrderByTemplateKeyAscVersionDesc(UUID orgId, UUID formId);

    Optional<AgreementTemplate> findTopByOrgIdAndFormIdIsNullAndTemplateKeyOrderByVersionDesc(UUID orgId, String templateKey);
    Optional<AgreementTemplate> findTopByOrgIdAndFormIdAndTemplateKeyOrderByVersionDesc(UUID orgId, UUID formId, String templateKey);

    List<AgreementTemplate> findByOrgIdAndFormIdIsNullAndTemplateKeyAndIsActiveTrue(UUID orgId, String templateKey);
    List<AgreementTemplate> findByOrgIdAndFormIdAndTemplateKeyAndIsActiveTrue(UUID orgId, UUID formId, String templateKey);

    List<AgreementTemplate> findByOrgIdAndFormIdIsNullAndTemplateKeyOrderByVersionAsc(UUID orgId, String templateKey);
    List<AgreementTemplate> findByOrgIdAndFormIdAndTemplateKeyOrderByVersionAsc(UUID orgId, UUID formId, String templateKey);
}
