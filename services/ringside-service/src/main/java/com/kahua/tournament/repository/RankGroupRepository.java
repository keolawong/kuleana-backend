package com.kahua.tournament.repository;

import com.kahua.tournament.entity.RankGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RankGroupRepository extends JpaRepository<RankGroup, UUID> {
    List<RankGroup> findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(UUID tournamentId, UUID orgId);
    List<RankGroup> findByTournamentIdAndOrgIdOrderByNameAsc(UUID tournamentId, UUID orgId);
    Optional<RankGroup> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<RankGroup> findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(UUID tournamentId, UUID orgId, String displayName);
}
