package com.kahua.tournament.repository;

import com.kahua.tournament.entity.TournamentModule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TournamentModuleRepository extends JpaRepository<TournamentModule, UUID> {
    List<TournamentModule> findByOrgIdAndIsActiveTrueOrderByNameAsc(UUID orgId);
    List<TournamentModule> findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(UUID tournamentId, UUID orgId);
    List<TournamentModule> findByTournamentIdAndOrgIdOrderByNameAsc(UUID tournamentId, UUID orgId);
    Optional<TournamentModule> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<TournamentModule> findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(UUID tournamentId, UUID orgId, String displayName);
    Optional<TournamentModule> findByTournamentIdAndOrgIdAndSourceIntakeJobId(UUID tournamentId, UUID orgId, String sourceIntakeJobId);
}
