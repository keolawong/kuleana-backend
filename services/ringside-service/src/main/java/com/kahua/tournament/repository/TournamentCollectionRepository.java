package com.kahua.tournament.repository;

import com.kahua.tournament.entity.TournamentCollection;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TournamentCollectionRepository extends JpaRepository<TournamentCollection, UUID> {
    List<TournamentCollection> findByOrgIdAndIsActiveTrueOrderByNameAsc(UUID orgId);
    Optional<TournamentCollection> findByOrgIdAndNameAndTournamentIdIsNull(UUID orgId, String name);
    Optional<TournamentCollection> findByIdAndOrgId(UUID id, UUID orgId);
}
