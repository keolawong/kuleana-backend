package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ProcessDefinition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProcessDefinitionRepository extends JpaRepository<ProcessDefinition, UUID> {
    Optional<ProcessDefinition> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<ProcessDefinition> findByOrgIdAndCodeAndVersion(UUID orgId, String code, Integer version);
    List<ProcessDefinition> findByOrgIdOrderByCodeAscVersionDesc(UUID orgId);

    @Query("SELECT COALESCE(MAX(d.version), 0) FROM ProcessDefinition d WHERE d.orgId = :orgId AND d.code = :code")
    int findMaxVersion(@Param("orgId") UUID orgId, @Param("code") String code);

    @Query("SELECT COALESCE(MAX(d.version), 0) FROM ProcessDefinition d WHERE d.orgId IS NULL AND d.code = :code")
    int findMaxGlobalVersion(@Param("code") String code);

    @Query("SELECT d FROM ProcessDefinition d WHERE (d.orgId = :orgId OR d.orgId IS NULL) ORDER BY d.code ASC, d.orgId NULLS LAST, d.version DESC")
    List<ProcessDefinition> findVisibleByOrgId(@Param("orgId") UUID orgId);

    @Query("SELECT d FROM ProcessDefinition d WHERE d.id = :id AND (d.orgId = :orgId OR d.orgId IS NULL)")
    Optional<ProcessDefinition> findVisibleByIdAndOrgId(@Param("id") UUID id, @Param("orgId") UUID orgId);

    Optional<ProcessDefinition> findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(UUID orgId, String code, String status);

    Optional<ProcessDefinition> findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc(String code, String status);
}
