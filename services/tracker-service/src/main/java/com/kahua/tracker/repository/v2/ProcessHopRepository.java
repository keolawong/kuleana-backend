package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ProcessHop;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface ProcessHopRepository extends JpaRepository<ProcessHop, UUID> {
    List<ProcessHop> findByOrgIdAndProcessIdOrderByHopSeqAscAttemptNoAsc(UUID orgId, UUID processId);

    @Query("SELECT COALESCE(MAX(h.hopSeq), 0) FROM ProcessHop h WHERE h.orgId = :orgId AND h.processId = :processId")
    int findMaxHopSeq(@Param("orgId") UUID orgId, @Param("processId") UUID processId);

    @Query("SELECT h FROM ProcessHop h WHERE h.completedAt IS NULL AND h.slaDueAt IS NOT NULL AND h.slaDueAt < :now AND h.status IN ('PENDING', 'IN_PROGRESS', 'WAITING_CONTROL')")
    List<ProcessHop> findStalledHops(@Param("now") OffsetDateTime now);

    @Query("SELECT DISTINCT h.actorId FROM ProcessHop h WHERE h.orgId = :orgId AND h.processId = :processId AND h.actorId IS NOT NULL")
    List<String> findDistinctActorsOnProcess(@Param("orgId") UUID orgId, @Param("processId") UUID processId);
}
