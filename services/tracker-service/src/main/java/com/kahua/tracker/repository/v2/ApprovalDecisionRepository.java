package com.kahua.tracker.repository.v2;

import com.kahua.tracker.entity.v2.ApprovalDecision;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ApprovalDecisionRepository extends JpaRepository<ApprovalDecision, UUID> {
    List<ApprovalDecision> findByApprovalRequestIdOrderByDecidedAtAsc(UUID approvalRequestId);
    long countByApprovalRequestIdAndDecision(UUID approvalRequestId, String decision);
    boolean existsByApprovalRequestIdAndApproverId(UUID approvalRequestId, String approverId);
}
