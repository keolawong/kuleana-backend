package com.kahua.tournament.repository;

import com.kahua.tournament.entity.Ring;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RingRepository extends JpaRepository<Ring, UUID> {
    List<Ring> findByTournamentIdOrderByDisplayOrderAsc(UUID tournamentId);
    Optional<Ring> findByIdAndOrgId(UUID id, UUID orgId);
}
