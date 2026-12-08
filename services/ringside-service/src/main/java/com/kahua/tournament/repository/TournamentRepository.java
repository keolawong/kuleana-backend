package com.kahua.tournament.repository;

import com.kahua.tournament.entity.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TournamentRepository extends JpaRepository<Tournament, UUID> {
    List<Tournament> findByOrgIdOrderByCreatedAtUtcDesc(UUID orgId);
    Optional<Tournament> findByIdAndOrgId(UUID id, UUID orgId);
    List<Tournament> findByOrgIdAndOperationId(UUID orgId, UUID operationId);
    List<Tournament> findByOrgIdAndSourceFormId(UUID orgId, UUID sourceFormId);
}
