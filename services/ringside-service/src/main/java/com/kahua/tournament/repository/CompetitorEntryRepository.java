package com.kahua.tournament.repository;

import com.kahua.tournament.entity.CompetitorEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CompetitorEntryRepository extends JpaRepository<CompetitorEntry, UUID> {
    List<CompetitorEntry> findByDivisionRunIdOrderBySeedAsc(UUID divisionRunId);
    Optional<CompetitorEntry> findByIdAndOrgId(UUID id, UUID orgId);
    List<CompetitorEntry> findBySourceSubmissionId(UUID sourceSubmissionId);
    void deleteByDivisionRunIdAndOrgId(UUID divisionRunId, UUID orgId);

    @Query("SELECT c.divisionRunId, COUNT(c) FROM CompetitorEntry c WHERE c.orgId = :orgId GROUP BY c.divisionRunId")
    List<Object[]> countByDivisionRunIdForOrg(@Param("orgId") UUID orgId);

    @Query("SELECT c.divisionRunId, COUNT(c) FROM CompetitorEntry c WHERE c.divisionRunId IN :runIds GROUP BY c.divisionRunId")
    List<Object[]> countByDivisionRunIdIn(@Param("runIds") List<UUID> runIds);
}
