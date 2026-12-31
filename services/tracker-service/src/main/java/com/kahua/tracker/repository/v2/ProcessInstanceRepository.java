package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ProcessInstance;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProcessInstanceRepository extends JpaRepository<ProcessInstance, UUID> {

    Optional<ProcessInstance> findByIdAndOrgId(UUID id, UUID orgId);

    Optional<ProcessInstance> findByOrgIdAndIdempotencyKey(UUID orgId, String idempotencyKey);

    Optional<ProcessInstance> findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(
            UUID orgId, UUID processDefId, String externalId);

    List<ProcessInstance> findByOrgIdAndParentProcessId(UUID orgId, UUID parentProcessId);

    List<ProcessInstance> findByOrgIdAndRootProcessIdOrderByDepthAscCreatedAtAsc(UUID orgId, UUID rootProcessId);

    @Query("SELECT COUNT(p) FROM ProcessInstance p WHERE p.orgId = :orgId AND p.parentProcessId = :parentId AND p.status NOT IN ('COMPLETED', 'CANCELLED', 'FAILED')")
    long countOpenChildren(@Param("orgId") UUID orgId, @Param("parentId") UUID parentId);

    @Query(value = """
            SELECT * FROM tracker.process_instance p
            WHERE p.org_id = :orgId
              AND p.parent_process_id = :parentId
              AND (CAST(:cursorTs AS timestamptz) IS NULL OR (p.created_at, p.id) < (CAST(:cursorTs AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY p.created_at DESC, p.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<ProcessInstance> findChildrenKeyset(
            @Param("orgId") UUID orgId,
            @Param("parentId") UUID parentId,
            @Param("cursorTs") OffsetDateTime cursorTs,
            @Param("cursorId") UUID cursorId,
            @Param("limit") int limit
    );

    @Query(value = """
            SELECT * FROM tracker.process_instance p
            WHERE p.org_id = :orgId
              AND (:rootOnly = FALSE OR p.depth = 0)
              AND (CAST(:status AS text) IS NULL OR p.status = CAST(:status AS text))
              AND (CAST(:controlState AS text) IS NULL OR p.control_state = CAST(:controlState AS text))
              AND (CAST(:ownerId AS text) IS NULL OR p.owner_id = CAST(:ownerId AS text))
              AND (CAST(:currentStepKey AS text) IS NULL OR p.current_step_key = CAST(:currentStepKey AS text))
              AND (CAST(:fromTs AS timestamptz) IS NULL OR p.created_at >= CAST(:fromTs AS timestamptz))
              AND (CAST(:toTs AS timestamptz) IS NULL OR p.created_at <= CAST(:toTs AS timestamptz))
              AND (CAST(:search AS text) IS NULL
                   OR p.external_id ILIKE CONCAT('%', CAST(:search AS text), '%')
                   OR CAST(p.id AS text) ILIKE CONCAT('%', CAST(:search AS text), '%'))
              AND (CAST(:cursorTs AS timestamptz) IS NULL OR (p.created_at, p.id) < (CAST(:cursorTs AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY p.created_at DESC, p.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<ProcessInstance> searchKeyset(
            @Param("orgId") UUID orgId,
            @Param("rootOnly") boolean rootOnly,
            @Param("status") String status,
            @Param("controlState") String controlState,
            @Param("ownerId") String ownerId,
            @Param("currentStepKey") String currentStepKey,
            @Param("fromTs") OffsetDateTime fromTs,
            @Param("toTs") OffsetDateTime toTs,
            @Param("search") String search,
            @Param("cursorTs") OffsetDateTime cursorTs,
            @Param("cursorId") UUID cursorId,
            @Param("limit") int limit
    );

    @Query("SELECT p FROM ProcessInstance p WHERE p.slaDueAt IS NOT NULL AND p.completedAt IS NULL AND p.slaDueAt < :now AND p.status NOT IN ('COMPLETED', 'CANCELLED', 'FAILED')")
    List<ProcessInstance> findSlaBreached(@Param("now") OffsetDateTime now);

    @Query("SELECT p FROM ProcessInstance p WHERE p.parentProcessId IS NOT NULL AND p.status NOT IN ('COMPLETED', 'CANCELLED', 'FAILED') AND EXISTS (SELECT 1 FROM ProcessInstance parent WHERE parent.id = p.parentProcessId AND parent.status = 'CANCELLED')")
    List<ProcessInstance> findOrphanedUnderCancelledParent();
}
