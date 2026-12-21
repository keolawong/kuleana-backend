package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.AuditCheckpoint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AuditCheckpointRepository extends JpaRepository<AuditCheckpoint, UUID> {
    List<AuditCheckpoint> findByOrgIdOrderByToSeqDesc(UUID orgId);
}
