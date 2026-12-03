package com.kahua.tournament.repository;

import com.kahua.tournament.entity.MatchOrHeat;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MatchOrHeatRepository extends JpaRepository<MatchOrHeat, UUID> {
    List<MatchOrHeat> findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(UUID divisionRunId);
    List<MatchOrHeat> findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(UUID divisionRunId);
    Optional<MatchOrHeat> findByIdAndOrgId(UUID id, UUID orgId);
    void deleteByDivisionRunIdAndOrgId(UUID divisionRunId, UUID orgId);
}
