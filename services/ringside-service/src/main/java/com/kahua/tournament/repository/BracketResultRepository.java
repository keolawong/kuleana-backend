package com.kahua.tournament.repository;

import com.kahua.tournament.entity.BracketResult;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BracketResultRepository extends JpaRepository<BracketResult, UUID> {
    List<BracketResult> findByDivisionRunIdAndOrgIdOrderByPlacementAsc(UUID divisionRunId, UUID orgId);
    List<BracketResult> findByDivisionRunIdInAndOrgIdOrderByPlacementAsc(List<UUID> divisionRunIds, UUID orgId);
    Optional<BracketResult> findByDivisionRunIdAndPersonIdAndOrgId(UUID divisionRunId, UUID personId, UUID orgId);
    Optional<BracketResult> findByIdAndOrgId(UUID id, UUID orgId);
    void deleteByDivisionRunIdAndOrgId(UUID divisionRunId, UUID orgId);
}
