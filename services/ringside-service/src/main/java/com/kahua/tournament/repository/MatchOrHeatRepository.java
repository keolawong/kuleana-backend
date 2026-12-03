package com.kahua.tournament.repository;

import com.kahua.tournament.entity.MatchOrHeat;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MatchOrHeatRepository extends JpaRepository<MatchOrHeat, UUID> {
    List<MatchOrHeat> findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(UUID divisionRunId);
    List<MatchOrHeat> findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(UUID divisionRunId);
    Optional<MatchOrHeat> findByIdAndOrgId(UUID id, UUID orgId);
    void deleteByDivisionRunIdAndOrgId(UUID divisionRunId, UUID orgId);

    @Query("SELECT m.divisionRunId, COUNT(m) FROM MatchOrHeat m WHERE m.orgId = :orgId GROUP BY m.divisionRunId")
    List<Object[]> countByDivisionRunIdForOrg(@Param("orgId") UUID orgId);

    @Query("SELECT m.divisionRunId, COUNT(m) FROM MatchOrHeat m WHERE m.divisionRunId IN :runIds GROUP BY m.divisionRunId")
    List<Object[]> countByDivisionRunIdIn(@Param("runIds") List<UUID> runIds);
}
