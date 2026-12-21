package com.kahua.tournament.repository;

import com.kahua.tournament.entity.DivisionAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DivisionAssignmentRepository extends JpaRepository<DivisionAssignment, UUID> {

    Optional<DivisionAssignment> findByIdAndOrgId(UUID id, UUID orgId);

    Optional<DivisionAssignment> findByOrgIdAndTournamentIdAndModuleIdAndPersonId(
        UUID orgId, UUID tournamentId, UUID moduleId, UUID personId
    );

    List<DivisionAssignment> findByOrgIdAndTournamentId(UUID orgId, UUID tournamentId);

    List<DivisionAssignment> findByOrgIdAndTournamentIdAndStatus(UUID orgId, UUID tournamentId, String status);

    List<DivisionAssignment> findByOrgIdAndTournamentIdAndModuleId(UUID orgId, UUID tournamentId, UUID moduleId);

    List<DivisionAssignment> findByOrgIdAndTournamentIdAndModuleIdAndStatus(
        UUID orgId, UUID tournamentId, UUID moduleId, String status
    );

    List<DivisionAssignment> findByOrgIdAndTournamentIdAndDivisionIdAndStatusIn(
        UUID orgId, UUID tournamentId, UUID divisionId, Collection<String> statuses
    );

    List<DivisionAssignment> findByOrgIdAndTournamentIdAndStatusIn(
        UUID orgId, UUID tournamentId, Collection<String> statuses
    );

    List<DivisionAssignment> findByOrgIdAndPersonId(UUID orgId, UUID personId);
}
