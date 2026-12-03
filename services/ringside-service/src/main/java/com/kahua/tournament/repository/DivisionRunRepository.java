package com.kahua.tournament.repository;

import com.kahua.tournament.entity.DivisionRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DivisionRunRepository extends JpaRepository<DivisionRun, UUID> {
    List<DivisionRun> findByTournamentIdOrderBySequenceOrderAsc(UUID tournamentId);
    List<DivisionRun> findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(UUID tournamentId, UUID orgId);
    List<DivisionRun> findByDivisionIdAndOrgIdAndIsActiveTrue(UUID divisionId, UUID orgId);
    List<DivisionRun> findByTournamentIdAndDivisionIdInAndOrgIdAndIsActiveTrue(UUID tournamentId, List<UUID> divisionIds, UUID orgId);
    List<DivisionRun> findByRingIdOrderBySequenceOrderAsc(UUID ringId);
    Optional<DivisionRun> findByIdAndOrgId(UUID id, UUID orgId);
    List<DivisionRun> findByTournamentIdAndSourceOptionId(UUID tournamentId, UUID sourceOptionId);
}
