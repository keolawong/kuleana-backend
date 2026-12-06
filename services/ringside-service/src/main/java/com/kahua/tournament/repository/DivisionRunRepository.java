package com.kahua.tournament.repository;

import com.kahua.tournament.entity.DivisionRun;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DivisionRunRepository extends JpaRepository<DivisionRun, UUID> {
    List<DivisionRun> findByTournamentIdOrderBySequenceOrderAsc(UUID tournamentId);
    List<DivisionRun> findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(UUID tournamentId, UUID orgId);

    @Query("""
        SELECT d FROM DivisionRun d
        WHERE d.tournamentId = :tournamentId
          AND d.orgId = :orgId
          AND d.isActive = true
          AND (:q = '' OR LOWER(COALESCE(d.displayName, d.name)) LIKE LOWER(CONCAT('%', :q, '%')))
        ORDER BY d.sequenceOrder ASC, d.name ASC
        """)
    Page<DivisionRun> searchActiveBrackets(
        @Param("tournamentId") UUID tournamentId,
        @Param("orgId") UUID orgId,
        @Param("q") String query,
        Pageable pageable
    );
    List<DivisionRun> findByDivisionIdAndOrgIdAndIsActiveTrue(UUID divisionId, UUID orgId);
    List<DivisionRun> findByTournamentIdAndDivisionIdInAndOrgIdAndIsActiveTrue(UUID tournamentId, List<UUID> divisionIds, UUID orgId);
    List<DivisionRun> findByRingIdOrderBySequenceOrderAsc(UUID ringId);
    Optional<DivisionRun> findByIdAndOrgId(UUID id, UUID orgId);
    List<DivisionRun> findByTournamentIdAndSourceOptionId(UUID tournamentId, UUID sourceOptionId);
}
