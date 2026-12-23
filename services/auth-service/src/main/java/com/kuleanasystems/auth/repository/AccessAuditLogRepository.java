package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.AccessAuditLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AccessAuditLogRepository extends JpaRepository<AccessAuditLog, UUID> {
    List<AccessAuditLog> findByToOrgIdOrFromOrgIdOrderByOccurredAtDesc(UUID toOrgId, UUID fromOrgId, Pageable pageable);
    List<AccessAuditLog> findAllByOrderByOccurredAtDesc(Pageable pageable);
}
