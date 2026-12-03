package com.kahua.tournament.repository;

import com.kahua.tournament.entity.CompetitorEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CompetitorEntryRepository extends JpaRepository<CompetitorEntry, UUID> {
    List<CompetitorEntry> findByDivisionRunIdOrderBySeedAsc(UUID divisionRunId);
    Optional<CompetitorEntry> findByIdAndOrgId(UUID id, UUID orgId);
    List<CompetitorEntry> findBySourceSubmissionId(UUID sourceSubmissionId);
    void deleteByDivisionRunIdAndOrgId(UUID divisionRunId, UUID orgId);
}
