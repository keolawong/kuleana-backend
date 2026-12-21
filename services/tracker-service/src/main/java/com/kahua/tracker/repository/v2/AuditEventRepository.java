package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.AuditEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AuditEventRepository extends JpaRepository<AuditEvent, UUID> {

    @Query(value = """
            SELECT * FROM tracker.audit_event a
            WHERE a.org_id = :orgId
              AND (CAST(:processId AS uuid) IS NULL OR a.process_id = CAST(:processId AS uuid))
              AND (CAST(:rootProcessId AS uuid) IS NULL OR a.root_process_id = CAST(:rootProcessId AS uuid))
              AND (CAST(:actorId AS text) IS NULL OR a.actor_id = CAST(:actorId AS text))
              AND (CAST(:action AS text) IS NULL OR a.action = CAST(:action AS text))
              AND (CAST(:cursorTs AS timestamptz) IS NULL OR (a.occurred_at, a.id) < (CAST(:cursorTs AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY a.occurred_at DESC, a.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<AuditEvent> searchKeyset(
            @Param("orgId") UUID orgId,
            @Param("processId") UUID processId,
            @Param("rootProcessId") UUID rootProcessId,
            @Param("actorId") String actorId,
            @Param("action") String action,
            @Param("cursorTs") OffsetDateTime cursorTs,
            @Param("cursorId") UUID cursorId,
            @Param("limit") int limit
    );

    @Query("SELECT a FROM AuditEvent a WHERE a.orgId = :orgId AND a.seq IS NOT NULL AND a.seq >= :fromSeq AND a.seq <= :toSeq ORDER BY a.seq ASC")
    List<AuditEvent> findSealedRange(@Param("orgId") UUID orgId, @Param("fromSeq") long fromSeq, @Param("toSeq") long toSeq);

    @Query("SELECT a FROM AuditEvent a WHERE a.orgId = :orgId AND a.seq IS NOT NULL ORDER BY a.seq DESC LIMIT 1")
    Optional<AuditEvent> findLatestSealed(@Param("orgId") UUID orgId);

    @Query("SELECT a FROM AuditEvent a WHERE a.orgId = :orgId AND a.seq IS NULL ORDER BY a.occurredAt ASC, a.id ASC")
    List<AuditEvent> findUnsealedByOrg(@Param("orgId") UUID orgId);

    @Query("SELECT DISTINCT a.orgId FROM AuditEvent a WHERE a.seq IS NULL")
    List<UUID> findOrgsWithUnsealedEvents();
}
