package com.kahua.tracker.service.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.ApprovalDecisionRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.ApprovalRequestResponse;
import com.kahua.tracker.entity.v2.ApprovalDecision;
import com.kahua.tracker.entity.v2.ApprovalRequest;
import com.kahua.tracker.entity.v2.ProcessInstance;
import com.kahua.tracker.repository.v2.ApprovalDecisionRepository;
import com.kahua.tracker.repository.v2.ApprovalRequestRepository;
import com.kahua.tracker.repository.v2.ControlFindingRepository;
import com.kahua.tracker.repository.v2.ProcessHopRepository;
import com.kahua.tracker.repository.v2.ProcessInstanceRepository;
import com.kahua.tracker.util.CanonicalJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ControlAndApprovalServiceTest {

    @Mock
    private ApprovalRequestRepository approvalRequestRepository;
    @Mock
    private ApprovalDecisionRepository approvalDecisionRepository;
    @Mock
    private ControlFindingRepository controlFindingRepository;
    @Mock
    private ProcessInstanceRepository processInstanceRepository;
    @Mock
    private ProcessHopRepository processHopRepository;
    @Mock
    private AuditLedgerService auditLedgerService;

    @InjectMocks
    private ControlAndApprovalService service;

    @Test
    void decide_blocksSelfApproval_priorActor_andPayloadHashMismatch() {
        UUID orgId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();
        byte[] hash = CanonicalJson.sha256Bytes("{\"action\":\"ADVANCE\"}");

        ApprovalRequest req = ApprovalRequest.builder()
                .id(reqId).orgId(orgId).processId(processId)
                .requestedBy("alice").requiredApprovals(1)
                .payloadHash(hash).status("PENDING")
                .expiresAt(OffsetDateTime.now().plusHours(4))
                .createdAt(OffsetDateTime.now()).build();

        when(approvalRequestRepository.findByIdAndOrgId(reqId, orgId)).thenReturn(Optional.of(req));

        // 1. Self-approval denied (SoD)
        ResponseStatusException selfEx = assertThrows(ResponseStatusException.class,
                () -> service.decide(orgId, reqId, "alice", List.of("CONTROL_APPROVER"),
                        new ApprovalDecisionRequest("APPROVE", "Self approving", CanonicalJson.toHex(hash))));
        assertEquals(403, selfEx.getStatusCode().value());

        // 2. Payload hash mismatch denied (409)
        ResponseStatusException hashEx = assertThrows(ResponseStatusException.class,
                () -> service.decide(orgId, reqId, "carol", List.of("CONTROL_APPROVER"),
                        new ApprovalDecisionRequest("APPROVE", "Valid comment", "deadbeef")));
        assertEquals(409, hashEx.getStatusCode().value());

        // 3. Prior actor on same process denied (SoD)
        when(processHopRepository.findDistinctActorsOnProcess(orgId, processId)).thenReturn(List.of("bob"));
        ResponseStatusException priorEx = assertThrows(ResponseStatusException.class,
                () -> service.decide(orgId, reqId, "bob", List.of("CONTROL_APPROVER"),
                        new ApprovalDecisionRequest("APPROVE", "Valid comment", CanonicalJson.toHex(hash))));
        assertEquals(403, priorEx.getStatusCode().value());
    }

    @Test
    void decide_approvesWhenFourEyesSatisfied_andUpdatesProcessControlState() {
        UUID orgId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();
        byte[] hash = CanonicalJson.sha256Bytes("{\"ok\":true}");

        ApprovalRequest req = ApprovalRequest.builder()
                .id(reqId).orgId(orgId).processId(processId)
                .requestedBy("alice").requiredApprovals(1)
                .payloadHash(hash).status("PENDING")
                .expiresAt(OffsetDateTime.now().plusHours(4))
                .createdAt(OffsetDateTime.now()).build();

        ProcessInstance proc = ProcessInstance.builder()
                .id(processId).orgId(orgId).status("BLOCKED").controlState("PENDING_APPROVAL").build();

        when(approvalRequestRepository.findByIdAndOrgId(reqId, orgId)).thenReturn(Optional.of(req));
        when(processHopRepository.findDistinctActorsOnProcess(orgId, processId)).thenReturn(List.of("alice"));
        when(approvalDecisionRepository.existsByApprovalRequestIdAndApproverId(reqId, "carol")).thenReturn(false);
        when(approvalDecisionRepository.save(any(ApprovalDecision.class))).thenAnswer(inv -> inv.getArgument(0));
        when(approvalDecisionRepository.countByApprovalRequestIdAndDecision(reqId, "APPROVE")).thenReturn(1L);
        when(processInstanceRepository.findByIdAndOrgId(processId, orgId)).thenReturn(Optional.of(proc));

        ApprovalRequestResponse res = service.decide(orgId, reqId, "carol", List.of("CONTROL_APPROVER"),
                new ApprovalDecisionRequest("APPROVE", "Reviewed and verified", CanonicalJson.toHex(hash)));

        assertEquals("APPROVED", res.status());
        assertEquals("WAIVED", proc.getControlState());
        assertEquals("ACTIVE", proc.getStatus());
    }
}
