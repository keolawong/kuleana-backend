package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ControlDefinition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ControlDefinitionRepository extends JpaRepository<ControlDefinition, UUID> {
    List<ControlDefinition> findByOrgIdAndIsActiveTrueAndControlTypeAndTriggerPoint(
            UUID orgId, String controlType, String triggerPoint);

    List<ControlDefinition> findByOrgIdAndIsActiveTrue(UUID orgId);

    List<ControlDefinition> findByOrgIdOrderByCodeAscVersionDesc(UUID orgId);

    @Query("SELECT COALESCE(MAX(c.version), 0) FROM ControlDefinition c WHERE c.orgId = :orgId AND c.code = :code")
    int findMaxVersion(@Param("orgId") UUID orgId, @Param("code") String code);

    @Query("SELECT COALESCE(MAX(c.version), 0) FROM ControlDefinition c WHERE c.orgId IS NULL AND c.code = :code")
    int findMaxGlobalVersion(@Param("code") String code);

    @Query("SELECT c FROM ControlDefinition c WHERE (c.orgId = :orgId OR c.orgId IS NULL) ORDER BY c.code ASC, c.orgId NULLS LAST, c.version DESC")
    List<ControlDefinition> findVisibleByOrgId(@Param("orgId") UUID orgId);

    @Query("SELECT c FROM ControlDefinition c WHERE c.isActive = true AND (c.orgId = :orgId OR c.orgId IS NULL) AND c.controlType = :controlType AND c.triggerPoint = :triggerPoint ORDER BY c.orgId NULLS FIRST, c.version ASC")
    List<ControlDefinition> findVisibleActiveByControlTypeAndTriggerPoint(
            @Param("orgId") UUID orgId,
            @Param("controlType") String controlType,
            @Param("triggerPoint") String triggerPoint);
    @Query("SELECT c FROM ControlDefinition c WHERE c.isActive = true AND c.orgId IS NULL AND UPPER(c.code) = UPPER(:code) ORDER BY c.version DESC LIMIT 1")
    java.util.Optional<ControlDefinition> findLatestActiveGlobalByCode(@Param("code") String code);
}
