package com.kahua.tournament.repository;

import com.kahua.tournament.entity.Division;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DivisionRepository extends JpaRepository<Division, UUID> {
    List<Division> findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(UUID moduleId, UUID orgId);
    List<Division> findByModuleIdInAndOrgIdAndIsActiveTrueOrderByNameAsc(List<UUID> moduleIds, UUID orgId);
    Optional<Division> findByIdAndOrgId(UUID id, UUID orgId);
}
