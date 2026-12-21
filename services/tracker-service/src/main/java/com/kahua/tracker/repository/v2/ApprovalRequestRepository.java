package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ApprovalRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ApprovalRequestRepository extends JpaRepository<ApprovalRequest, UUID> {
    Optional<ApprovalRequest> findByIdAndOrgId(UUID id, UUID orgId);

    @Query(value = """
            SELECT * FROM tracker.approval_request a
            WHERE a.org_id = :orgId
              AND (CAST(:status AS text) IS NULL OR a.status = CAST(:status AS text))
              AND (CAST(:cursorTs AS timestamptz) IS NULL OR (a.created_at, a.id) < (CAST(:cursorTs AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY a.created_at DESC, a.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<ApprovalRequest> searchKeyset(
            @Param("orgId") UUID orgId,
            @Param("status") String status,
            @Param("cursorTs") OffsetDateTime cursorTs,
            @Param("cursorId") UUID cursorId,
            @Param("limit") int limit
    );
}
