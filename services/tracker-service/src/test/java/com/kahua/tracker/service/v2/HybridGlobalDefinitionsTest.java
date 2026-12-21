package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.ControlDefinitionResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.CreateControlDefinitionRequest;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessSummaryResponse;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.entity.v2.*;
import com.kahua.tracker.repository.v2.*;
import com.kahua.tracker.security.TrackerAccessService;
import com.kahua.tracker.util.UuidV7;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HybridGlobalDefinitionsTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void spawnProcess_fallsBackToGlobalDefinition_andPrefersOrgOverride() {
        UUID orgId = UUID.randomUUID();
        UUID globalDefId = UUID.randomUUID();
        UUID orgDefId = UUID.randomUUID();

        ProcessDefinitionRepository defRepo = mock(ProcessDefinitionRepository.class);
        ProcessStepDefinitionRepository stepRepo = mock(ProcessStepDefinitionRepository.class);
        ProcessStepEdgeRepository edgeRepo = mock(ProcessStepEdgeRepository.class);
        ProcessInstanceRepository procRepo = mock(ProcessInstanceRepository.class);
        ProcessHopRepository hopRepo = mock(ProcessHopRepository.class);
        ControlDefinitionRepository ctrlDefRepo = mock(ControlDefinitionRepository.class);
        ControlEvaluationRepository ctrlEvalRepo = mock(ControlEvaluationRepository.class);
        ControlFindingRepository findingRepo = mock(ControlFindingRepository.class);
        ControlAndApprovalService approvalSvc = mock(ControlAndApprovalService.class);
        AuditLedgerService auditSvc = mock(AuditLedgerService.class);
        DashboardAndStreamService streamSvc = mock(DashboardAndStreamService.class);

        ProcessTransitionService service = new ProcessTransitionService(
                defRepo, stepRepo, edgeRepo, procRepo, hopRepo,
                ctrlDefRepo, ctrlEvalRepo, findingRepo, approvalSvc,
                new ReconciliationControlEvaluator(mapper), auditSvc, streamSvc, mapper
        );

        ProcessDefinition globalDef = ProcessDefinition.builder()
                .id(globalDefId).orgId(null).code("DAILY_RECON").version(1).status("PUBLISHED").build();
        ProcessDefinition orgDef = ProcessDefinition.builder()
                .id(orgDefId).orgId(orgId).code("DAILY_RECON").version(1).status("PUBLISHED").build();

        when(stepRepo.findByProcessDefIdOrderBySeqHintAsc(any())).thenReturn(List.of());
        when(procRepo.save(any(ProcessInstance.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. No org override -> falls back to global definition
        when(defRepo.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "DAILY_RECON", "PUBLISHED"))
                .thenReturn(Optional.empty());
        when(defRepo.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("DAILY_RECON", "PUBLISHED"))
                .thenReturn(Optional.of(globalDef));

        ProcessSummaryResponse fromGlobal = service.spawnProcess(
                orgId, "DAILY_RECON", null, null, "ext-g", null, "alice", null, "alice", List.of("OPERATOR"));
        assertEquals(globalDefId, fromGlobal.processDefId());

        // 2. Org override exists -> org definition takes precedence
        when(defRepo.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "DAILY_RECON", "PUBLISHED"))
                .thenReturn(Optional.of(orgDef));

        ProcessSummaryResponse fromOrg = service.spawnProcess(
                orgId, "DAILY_RECON", null, null, "ext-o", null, "alice", null, "alice", List.of("OPERATOR"));
        assertEquals(orgDefId, fromOrg.processDefId());
    }

    @Test
    void createControlDefinition_rejectsWeakeningGlobalBaseline_andAllowsStricterOverride() {
        UUID orgId = UUID.randomUUID();
        ControlDefinitionRepository ctrlDefRepo = mock(ControlDefinitionRepository.class);
        AuditLedgerService auditSvc = mock(AuditLedgerService.class);

        ControlAndApprovalService service = new ControlAndApprovalService(
                mock(ApprovalRequestRepository.class),
                mock(ApprovalDecisionRepository.class),
                ctrlDefRepo,
                mock(ControlEvaluationRepository.class),
                mock(ControlFindingRepository.class),
                mock(ProcessInstanceRepository.class),
                mock(ProcessHopRepository.class),
                auditSvc
        );

        ControlDefinition globalBaseline = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(null).code("BAL_BASELINE").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION")
                .failAction("ROUTE_TO_APPROVAL").severity("HIGH")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance").put("tolerance", "1.00"))
                .isActive(true).build();

        when(ctrlDefRepo.findLatestActiveGlobalByCode("BAL_BASELINE")).thenReturn(Optional.of(globalBaseline));
        when(ctrlDefRepo.findMaxVersion(orgId, "BAL_BASELINE")).thenReturn(0);
        when(ctrlDefRepo.save(any(ControlDefinition.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Weakening failAction (ROUTE_TO_APPROVAL -> ALERT) rejected 422
        CreateControlDefinitionRequest weakerAction = new CreateControlDefinitionRequest(
                "BAL_BASELINE", "Weaker Action", null, "PREVENTATIVE", null, null, "PRE_TRANSITION",
                mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance").put("tolerance", "1.00"),
                "HIGH", "ALERT", false);
        ResponseStatusException ex1 = assertThrows(ResponseStatusException.class,
                () -> service.createControlDefinition(orgId, "admin", List.of("ADMIN"), weakerAction));
        assertEquals(422, ex1.getStatusCode().value());

        // 2. Loosening tolerance (1.00 -> 5.00) rejected 422
        CreateControlDefinitionRequest looserTolerance = new CreateControlDefinitionRequest(
                "BAL_BASELINE", "Looser Tolerance", null, "PREVENTATIVE", null, null, "PRE_TRANSITION",
                mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance").put("tolerance", "5.00"),
                "HIGH", "BLOCK", false);
        ResponseStatusException ex2 = assertThrows(ResponseStatusException.class,
                () -> service.createControlDefinition(orgId, "admin", List.of("ADMIN"), looserTolerance));
        assertEquals(422, ex2.getStatusCode().value());

        // 3. Stricter override (BLOCK + tolerance 0.25) accepted
        CreateControlDefinitionRequest stricter = new CreateControlDefinitionRequest(
                "BAL_BASELINE", "Stricter Org Rule", null, "PREVENTATIVE", null, null, "PRE_TRANSITION",
                mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance").put("tolerance", "0.25"),
                "HIGH", "BLOCK", false);
        ControlDefinitionResponse saved = service.createControlDefinition(orgId, "admin", List.of("ADMIN"), stricter);
        assertEquals("BLOCK", saved.failAction());
        assertFalse(saved.isGlobal());
    }

    @Test
    void transition_enforcesGlobalBaselineEvenIfWeakerOrgControlExists() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();

        ProcessInstanceRepository procRepo = mock(ProcessInstanceRepository.class);
        ProcessHopRepository hopRepo = mock(ProcessHopRepository.class);
        ControlDefinitionRepository ctrlDefRepo = mock(ControlDefinitionRepository.class);
        ControlEvaluationRepository ctrlEvalRepo = mock(ControlEvaluationRepository.class);

        ProcessTransitionService service = new ProcessTransitionService(
                mock(ProcessDefinitionRepository.class),
                mock(ProcessStepDefinitionRepository.class),
                mock(ProcessStepEdgeRepository.class),
                procRepo, hopRepo, ctrlDefRepo, ctrlEvalRepo,
                mock(ControlFindingRepository.class),
                mock(ControlAndApprovalService.class),
                new ReconciliationControlEvaluator(mapper),
                mock(AuditLedgerService.class),
                mock(DashboardAndStreamService.class),
                mapper
        );

        ProcessInstance proc = ProcessInstance.builder()
                .id(processId).orgId(orgId).processDefId(defId).rootProcessId(processId)
                .status("RUNNING").controlState("CLEAR").currentStepKey("CHECK")
                .completedSteps(0).totalSteps(2).createdAt(OffsetDateTime.now()).build();
        ProcessHop prevHop = ProcessHop.builder()
                .id(UuidV7.generate()).stepKey("OPEN").hopSeq(1).attemptNo((short) 1)
                .status("IN_PROGRESS").payloadJsonb(mapper.createObjectNode().put("balance", "100.00"))
                .createdAt(OffsetDateTime.now()).build();

        ControlDefinition globalStrict = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(null).code("BAL_CHECK").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION").failAction("BLOCK").severity("HIGH")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance").put("tolerance", "0.00"))
                .build();
        ControlDefinition weakerOrg = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(orgId).code("BAL_CHECK").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION").failAction("ALERT").severity("LOW")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance").put("tolerance", "10.00"))
                .build();

        when(procRepo.findByIdAndOrgId(processId, orgId)).thenReturn(Optional.of(proc));
        when(hopRepo.findByOrgIdAndProcessIdOrderByHopSeqAscAttemptNoAsc(orgId, processId)).thenReturn(List.of(prevHop));
        when(ctrlDefRepo.findVisibleActiveByControlTypeAndTriggerPoint(orgId, "PREVENTATIVE", "PRE_TRANSITION"))
                .thenReturn(List.of(globalStrict, weakerOrg));
        when(ctrlEvalRepo.save(any(ControlEvaluation.class))).thenAnswer(inv -> {
            ControlEvaluation ev = inv.getArgument(0);
            if (ev.getId() == null) ev.setId(UuidV7.generate());
            return ev;
        });

        // Must STILL be BLOCKED (422) by global baseline even though weakerOrg exists
        ResponseStatusException blocked = assertThrows(ResponseStatusException.class, () -> service.transition(
                orgId, processId, "alice", List.of("OPERATOR"),
                new ProcessTransitionRequest("ADVANCE", "CLOSE", null, null, null, null,
                        mapper.createObjectNode().put("balance", "99.50"))));
        assertEquals(422, blocked.getStatusCode().value());
    }

    @Test
    void requireSuperAdmin_rejectsOrgAdmin_andAllowsSuperAdmin() {
        TrackerAccessService access = new TrackerAccessService();
        UUID orgId = UUID.randomUUID();

        Authentication orgAdmin = new UsernamePasswordAuthenticationToken(
                "org-admin", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ORG_" + orgId)));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> access.requireSuperAdmin(orgAdmin, "create global definitions"));
        assertEquals(403, ex.getStatusCode().value());

        Authentication superAdmin = new UsernamePasswordAuthenticationToken(
                "super-admin", null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPERADMIN"), new SimpleGrantedAuthority("ORG_" + orgId)));
        assertDoesNotThrow(() -> access.requireSuperAdmin(superAdmin, "create global definitions"));
    }
}
