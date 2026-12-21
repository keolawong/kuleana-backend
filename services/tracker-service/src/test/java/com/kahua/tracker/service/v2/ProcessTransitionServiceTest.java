package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessOverrideRequest;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessSummaryResponse;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionResponse;
import com.kahua.tracker.entity.v2.*;
import com.kahua.tracker.repository.v2.*;
import com.kahua.tracker.util.UuidV7;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProcessTransitionServiceTest {

    @Mock private ProcessDefinitionRepository definitionRepository;
    @Mock private ProcessStepDefinitionRepository stepDefinitionRepository;
    @Mock private ProcessStepEdgeRepository stepEdgeRepository;
    @Mock private ProcessInstanceRepository processInstanceRepository;
    @Mock private ProcessHopRepository processHopRepository;
    @Mock private ControlDefinitionRepository controlDefinitionRepository;
    @Mock private ControlEvaluationRepository controlEvaluationRepository;
    @Mock private ControlFindingRepository controlFindingRepository;
    @Mock private ControlAndApprovalService controlAndApprovalService;
    @Mock private ReconciliationControlEvaluator reconciliationControlEvaluator;
    @Mock private AuditLedgerService auditLedgerService;
    @Mock private DashboardAndStreamService dashboardAndStreamService;

    private ProcessTransitionService service;

    @BeforeEach
    void setUp() {
        service = new ProcessTransitionService(
                definitionRepository, stepDefinitionRepository, stepEdgeRepository,
                processInstanceRepository, processHopRepository, controlDefinitionRepository,
                controlEvaluationRepository, controlFindingRepository, controlAndApprovalService,
                reconciliationControlEvaluator, auditLedgerService,
                dashboardAndStreamService, new ObjectMapper().findAndRegisterModules()
        );
    }

    @Test
    void spawnChild_buildsHierarchyPathAndDepth_andRejectsCancelledParent() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID parentId = UuidV7.generate();
        String parentLabel = UuidV7.toLtreeLabel(parentId);

        ProcessDefinition def = ProcessDefinition.builder()
                .id(defId).orgId(orgId).code("ASSET_FLOW").version(1).status("PUBLISHED").build();
        ProcessStepDefinition step1 = ProcessStepDefinition.builder()
                .id(UUID.randomUUID()).processDefId(defId).stepKey("INTAKE").name("Intake").stepType("TASK").seqHint(1).build();
        ProcessInstance parent = ProcessInstance.builder()
                .id(parentId).orgId(orgId).rootProcessId(parentId).depth((short) 0)
                .path(parentLabel).status("ACTIVE").childCount(0).build();

        when(definitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "ASSET_FLOW", "PUBLISHED"))
                .thenReturn(Optional.of(def));
        when(stepDefinitionRepository.findByProcessDefIdOrderBySeqHintAsc(defId)).thenReturn(List.of(step1));
        when(processInstanceRepository.findByIdAndOrgId(parentId, orgId)).thenReturn(Optional.of(parent));
        when(processInstanceRepository.save(any(ProcessInstance.class))).thenAnswer(inv -> inv.getArgument(0));
        when(processHopRepository.save(any(ProcessHop.class))).thenAnswer(inv -> inv.getArgument(0));

        ProcessSummaryResponse child = service.spawnProcess(
                orgId, "ASSET_FLOW", parentId, UUID.randomUUID(), "ext-1", null,
                "owner1", null, "alice", List.of("OPERATOR"));

        assertEquals(parentId, child.rootId());
        assertEquals(parentId, child.parentId());
        assertEquals((short) 1, child.depth());
        assertTrue(child.path().startsWith(parentLabel + "."));
        assertEquals(1, parent.getChildCount());

        parent.setStatus("CANCELLED");
        assertThrows(IllegalStateException.class, () -> service.spawnProcess(
                orgId, "ASSET_FLOW", parentId, null, "ext-2", null,
                "owner1", null, "alice", List.of("OPERATOR")));
    }

    @Test
    void transition_blocksCompleteWhenOpenChildrenExist() {
        UUID orgId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();
        ProcessInstance proc = ProcessInstance.builder()
                .id(processId).orgId(orgId).rootProcessId(processId).status("ACTIVE")
                .controlState("CLEAR").createdAt(OffsetDateTime.now()).build();

        when(processInstanceRepository.findByIdAndOrgId(processId, orgId)).thenReturn(Optional.of(proc));
        when(processInstanceRepository.countOpenChildren(orgId, processId)).thenReturn(2L);

        assertThrows(IllegalStateException.class, () -> service.transition(
                orgId, processId, "alice", List.of("OPERATOR"),
                new ProcessTransitionRequest("COMPLETE", null, null, null, null, null, null)));
    }

    @Test
    void requestOverride_rejectsInvalidReasonCode_andRoutesValidOverrideToApproval() {
        UUID orgId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();
        ProcessInstance proc = ProcessInstance.builder()
                .id(processId).orgId(orgId).rootProcessId(processId).status("ACTIVE")
                .controlState("CLEAR").currentStepKey("VALIDATE").build();

        assertThrows(IllegalArgumentException.class, () -> service.requestOverride(
                orgId, processId, "alice", List.of("OPERATOR"),
                new ProcessOverrideRequest("BAD_REASON", "Long enough justification text", "INC-100", null, false, null)));

        UUID approvalId = UUID.randomUUID();
        when(processInstanceRepository.findByIdAndOrgId(processId, orgId)).thenReturn(Optional.of(proc));
        when(controlAndApprovalService.createApprovalRequest(
                eq(orgId), eq(processId), isNull(), isNull(), eq("alice"), eq(1), any(), eq("EMERGENCY"), any(), eq(24)))
                .thenReturn(ApprovalRequest.builder().id(approvalId).build());

        ProcessTransitionResponse res = service.requestOverride(
                orgId, processId, "alice", List.of("OPERATOR"),
                new ProcessOverrideRequest("EMERGENCY", "Urgent customer outage workaround", "INC-999", null, true, null));

        assertEquals(approvalId, res.approvalRequestId());
        assertEquals("PENDING_APPROVAL", proc.getControlState());
    }
}
