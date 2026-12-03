package com.kahua.tournament.repository;

import com.kahua.tournament.entity.TournamentRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TournamentRoleRepository extends JpaRepository<TournamentRole, UUID> {
    List<TournamentRole> findByOrgIdAndIsActiveTrueOrderByNameAsc(UUID orgId);
    Optional<TournamentRole> findByOrgIdAndNameIgnoreCase(UUID orgId, String name);
    Optional<TournamentRole> findByIdAndOrgId(UUID id, UUID orgId);
}
