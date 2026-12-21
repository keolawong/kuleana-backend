package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ProcessStepDefinition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProcessStepDefinitionRepository extends JpaRepository<ProcessStepDefinition, UUID> {
    List<ProcessStepDefinition> findByProcessDefIdOrderBySeqHintAsc(UUID processDefId);
    Optional<ProcessStepDefinition> findByProcessDefIdAndStepKey(UUID processDefId, String stepKey);
}
