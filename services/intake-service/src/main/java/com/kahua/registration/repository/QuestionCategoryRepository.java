package com.kahua.registration.repository;

import com.kahua.registration.entity.QuestionCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QuestionCategoryRepository extends JpaRepository<QuestionCategory, UUID> {
    long countByOrgId(UUID orgId);
    List<QuestionCategory> findByOrgIdOrderBySortOrderAscLabelAsc(UUID orgId);
    List<QuestionCategory> findByOrgIdAndIsActiveTrueOrderBySortOrderAscLabelAsc(UUID orgId);
    Optional<QuestionCategory> findByOrgIdAndCodeIgnoreCase(UUID orgId, String code);
}
