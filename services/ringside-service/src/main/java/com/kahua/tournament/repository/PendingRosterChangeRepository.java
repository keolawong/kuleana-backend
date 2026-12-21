package com.kahua.tournament.repository;

import com.kahua.tournament.entity.PendingRosterChange;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PendingRosterChangeRepository extends JpaRepository<PendingRosterChange, UUID> {
    List<PendingRosterChange> findByTournamentIdAndStatusOrderByCreatedAtUtcDesc(UUID tournamentId, String status);
    List<PendingRosterChange> findByTournamentIdAndChangeTypeAndStatusOrderByCreatedAtUtcDesc(UUID tournamentId, String changeType, String status);
    Optional<PendingRosterChange> findByIdAndOrgId(UUID id, UUID orgId);
}
