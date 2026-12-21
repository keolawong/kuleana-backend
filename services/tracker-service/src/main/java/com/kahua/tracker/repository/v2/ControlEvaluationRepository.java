package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ControlEvaluation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ControlEvaluationRepository extends JpaRepository<ControlEvaluation, UUID> {
    List<ControlEvaluation> findByOrgIdAndProcessIdOrderByEvaluatedAtDesc(UUID orgId, UUID processId);
}
