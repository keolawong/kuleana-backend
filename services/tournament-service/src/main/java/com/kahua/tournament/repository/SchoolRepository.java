package com.kahua.tournament.repository;

import com.kahua.tournament.entity.School;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SchoolRepository extends JpaRepository<School, UUID> {
    List<School> findByOrgIdAndIsActiveTrueOrderByNameAsc(UUID orgId);
    List<School> findByOrgIdOrderByNameAsc(UUID orgId);
    Optional<School> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<School> findByOrgIdAndNameIgnoreCase(UUID orgId, String name);
}
