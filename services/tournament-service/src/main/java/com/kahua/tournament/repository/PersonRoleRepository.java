package com.kahua.tournament.repository;

import com.kahua.tournament.entity.PersonRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PersonRoleRepository extends JpaRepository<PersonRole, UUID> {
    List<PersonRole> findByTournamentIdAndOrgIdAndIsActiveTrue(UUID tournamentId, UUID orgId);
    List<PersonRole> findByPersonIdAndTournamentIdAndOrgId(UUID personId, UUID tournamentId, UUID orgId);
    Optional<PersonRole> findByPersonIdAndTournamentIdAndRoleIdAndOrgId(UUID personId, UUID tournamentId, UUID roleId, UUID orgId);
}
