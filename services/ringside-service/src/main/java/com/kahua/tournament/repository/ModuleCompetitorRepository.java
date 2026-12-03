package com.kahua.tournament.repository;

import com.kahua.tournament.entity.ModuleCompetitor;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModuleCompetitorRepository extends JpaRepository<ModuleCompetitor, UUID> {
    List<ModuleCompetitor> findByOrgIdAndIsActiveTrue(UUID orgId);
    List<ModuleCompetitor> findByModuleIdAndOrgIdAndIsActiveTrue(UUID moduleId, UUID orgId);
    List<ModuleCompetitor> findByPersonIdAndOrgIdAndIsActiveTrue(UUID personId, UUID orgId);
    Optional<ModuleCompetitor> findByModuleIdAndPersonIdAndOrgId(UUID moduleId, UUID personId, UUID orgId);
}
