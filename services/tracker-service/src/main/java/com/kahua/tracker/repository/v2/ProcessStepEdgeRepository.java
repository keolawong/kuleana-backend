package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ProcessStepEdge;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ProcessStepEdgeRepository extends JpaRepository<ProcessStepEdge, UUID> {
    List<ProcessStepEdge> findByProcessDefId(UUID processDefId);
    List<ProcessStepEdge> findByProcessDefIdAndFromStepId(UUID processDefId, UUID fromStepId);
}
