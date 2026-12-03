package com.kahua.tournament.repository;

import com.kahua.tournament.entity.Rank;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RankRepository extends JpaRepository<Rank, UUID> {
    List<Rank> findByOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(UUID orgId);
    List<Rank> findByOrgIdOrderByDisplayOrderAsc(UUID orgId);
    Optional<Rank> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<Rank> findByOrgIdAndDisplayTextIgnoreCase(UUID orgId, String displayText);
}
