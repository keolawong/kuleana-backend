package com.kahua.tournament.repository;

import com.kahua.tournament.entity.ModuleCompetitor;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModuleCompetitorRepository extends JpaRepository<ModuleCompetitor, UUID> {
    List<ModuleCompetitor> findByOrgIdAndIsActiveTrue(UUID orgId);
    List<ModuleCompetitor> findByModuleIdAndOrgIdAndIsActiveTrue(UUID moduleId, UUID orgId);
    List<ModuleCompetitor> findByPersonIdAndOrgIdAndIsActiveTrue(UUID personId, UUID orgId);
    Optional<ModuleCompetitor> findByModuleIdAndPersonIdAndOrgId(UUID moduleId, UUID personId, UUID orgId);

    @Query("""
        SELECT mc.personId, m.id, m.name, COALESCE(m.displayName, m.name), m.tournamentId
        FROM ModuleCompetitor mc
        JOIN TournamentModule m ON mc.moduleId = m.id
        WHERE mc.orgId = :orgId
          AND mc.isActive = true
          AND m.isActive = true
          AND mc.personId IN :personIds
          AND (:tournamentId IS NULL OR m.tournamentId = :tournamentId)
        ORDER BY m.name ASC
        """)
    List<Object[]> findActiveEventsForPersons(
        @Param("orgId") UUID orgId,
        @Param("personIds") List<UUID> personIds,
        @Param("tournamentId") UUID tournamentId
    );
}
