package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ControlFinding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface ControlFindingRepository extends JpaRepository<ControlFinding, UUID> {

    @Query(value = """
            SELECT * FROM tracker.control_finding f
            WHERE f.org_id = :orgId
              AND (CAST(:status AS text) IS NULL OR f.status = CAST(:status AS text))
              AND (CAST(:severity AS text) IS NULL OR f.severity = CAST(:severity AS text))
              AND (CAST(:cursorTs AS timestamptz) IS NULL OR (f.created_at, f.id) < (CAST(:cursorTs AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY f.created_at DESC, f.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<ControlFinding> searchKeyset(
            @Param("orgId") UUID orgId,
            @Param("status") String status,
            @Param("severity") String severity,
            @Param("cursorTs") OffsetDateTime cursorTs,
            @Param("cursorId") UUID cursorId,
            @Param("limit") int limit
    );

    boolean existsByOrgIdAndProcessIdAndHopIdAndStatus(UUID orgId, UUID processId, UUID hopId, String status);
}
