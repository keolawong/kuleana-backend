package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionResponse;
import com.kahua.tracker.entity.v2.*;
import com.kahua.tracker.repository.v2.*;
import com.kahua.tracker.util.UuidV7;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ReconciliationControlEvaluatorTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final ReconciliationControlEvaluator evaluator = new ReconciliationControlEvaluator(mapper);

    @Test
    void countMatch_passesWhenExact_andFailsWithVariance() {
        ControlDefinition ctrl = control("COUNT_CTRL", "COUNT_MATCH", "PREVIOUS_HOP", "0");
        ProcessHop prev = hop("INTAKE", mapper.createObjectNode().put("count", 42));

        ReconciliationControlEvaluator.EvaluationResult pass = evaluator.evaluate(
                ctrl, null, List.of(prev), mapper.createObjectNode().put("count", 42), null, null);
        assertEquals("PASS", pass.outcome());
        assertEquals("0", pass.evidence().get("variance").asText());

        ReconciliationControlEvaluator.EvaluationResult fail = evaluator.evaluate(
                ctrl, null, List.of(prev), mapper.createObjectNode().put("count", 40), null, null);
        assertEquals("FAIL", fail.outcome());
        assertEquals("42", fail.evidence().get("expected").asText());
        assertEquals("40", fail.evidence().get("actual").asText());
        assertEquals("-2", fail.evidence().get("variance").asText());
    }

    @Test
    void balanceMatch_supportsStepKeyReferenceAndTolerance() {
        ObjectNode rule = mapper.createObjectNode()
                .put("ruleType", "BALANCE_MATCH")
                .put("field", "balance")
                .put("referenceSource", "STEP_KEY:COUNT_IN")
                .put("tolerance", "0.05");
        ControlDefinition ctrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).code("BAL_MATCH").ruleJsonb(rule).build();

        ProcessHop step1 = hop("COUNT_IN", mapper.createObjectNode().put("balance", "100.00"));
        ProcessHop step2 = hop("INTERMEDIATE", mapper.createObjectNode().put("balance", "999.99"));

        // Within tolerance (0.04 <= 0.05)
        var pass = evaluator.evaluate(ctrl, null, List.of(step1, step2),
                mapper.createObjectNode().put("balance", "100.04"), null, null);
        assertEquals("PASS", pass.outcome());
        assertEquals("0.04", pass.evidence().get("variance").asText());

        // Exceeds tolerance (0.10 > 0.05)
        var fail = evaluator.evaluate(ctrl, null, List.of(step1, step2),
                mapper.createObjectNode().put("balance", "99.90"), null, null);
        assertEquals("FAIL", fail.outcome());
        assertEquals("-0.10", fail.evidence().get("variance").asText());
    }

    @Test
    void balanceEquation_usesExactBigDecimalPrecision_pointOnePlusPointTwoEqualsPointThree() {
        ObjectNode rule = mapper.createObjectNode()
                .put("ruleType", "BALANCE_EQUATION")
                .put("baseField", "balance")
                .put("deltaField", "delta")
                .put("targetField", "balance")
                .put("referenceSource", "PREVIOUS_HOP")
                .put("tolerance", "0.00");
        ControlDefinition ctrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).code("BAL_EQ").ruleJsonb(rule).build();

        ProcessHop prev = hop("OPEN", mapper.createObjectNode().put("balance", "0.10"));
        ObjectNode curr = mapper.createObjectNode().put("delta", "0.20").put("balance", "0.30");

        var pass = evaluator.evaluate(ctrl, null, List.of(prev), curr, null, null);
        assertEquals("PASS", pass.outcome());
        assertEquals("0.30", pass.evidence().get("expected").asText());
        assertEquals("0.00", pass.evidence().get("variance").asText());

        ObjectNode badCurr = mapper.createObjectNode().put("delta", "0.20").put("balance", "0.31");
        var fail = evaluator.evaluate(ctrl, null, List.of(prev), badCurr, null, null);
        assertEquals("FAIL", fail.outcome());
        assertEquals("0.01", fail.evidence().get("variance").asText());
    }

    @Test
    void childCountAndBalanceSumMatch_reconcilesParentAgainstChildren() {
        ControlDefinition countCtrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).code("CHILD_CNT")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "CHILD_COUNT_SUM_MATCH").put("field", "count"))
                .build();
        ControlDefinition balCtrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).code("CHILD_BAL")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "CHILD_BALANCE_SUM_MATCH").put("field", "balance"))
                .build();

        List<JsonNode> children = List.of(
                mapper.createObjectNode().put("count", 10).put("balance", "250.25"),
                mapper.createObjectNode().put("count", 15).put("balance", "749.75")
        );

        var cPass = evaluator.evaluate(countCtrl, null, List.of(),
                mapper.createObjectNode().put("count", 25), List.of(), children);
        assertEquals("PASS", cPass.outcome());
        assertEquals("25", cPass.evidence().get("actual").asText());

        var bFail = evaluator.evaluate(balCtrl, null, List.of(),
                mapper.createObjectNode().put("balance", "1050.00"), List.of(), children);
        assertEquals("FAIL", bFail.outcome());
        assertEquals("1000.00", bFail.evidence().get("actual").asText());
        assertEquals("-50.00", bFail.evidence().get("variance").asText());
    }

    @Test
    void processTransitionService_enforcesBlock_routeToApproval_andOpenException() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();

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

        ProcessTransitionService txService = new ProcessTransitionService(
                defRepo, stepRepo, edgeRepo, procRepo, hopRepo,
                ctrlDefRepo, ctrlEvalRepo, findingRepo, approvalSvc,
                evaluator, auditSvc, streamSvc, mapper
        );

        ProcessInstance proc = ProcessInstance.builder()
                .id(processId).orgId(orgId).processDefId(defId).rootProcessId(processId)
                .status("RUNNING").controlState("CLEAR").currentStepKey("RECONCILE")
                .completedSteps(0).totalSteps(2).createdAt(OffsetDateTime.now()).build();
        ProcessHop prevHop = hop("COUNT", mapper.createObjectNode().put("balance", "500.00"));
        prevHop.setStatus("IN_PROGRESS");

        when(procRepo.findByIdAndOrgId(processId, orgId)).thenReturn(Optional.of(proc));
        when(hopRepo.findByOrgIdAndProcessIdOrderByHopSeqAscAttemptNoAsc(orgId, processId)).thenReturn(List.of(prevHop));
        when(ctrlEvalRepo.save(any(ControlEvaluation.class))).thenAnswer(inv -> {
            ControlEvaluation ev = inv.getArgument(0);
            if (ev.getId() == null) ev.setId(UuidV7.generate());
            return ev;
        });

        ProcessTransitionRequest mismatchReq = new ProcessTransitionRequest(
                "ADVANCE", "CLOSE", null, null, null, null,
                mapper.createObjectNode().put("balance", "480.00"));

        // 1. BLOCK -> 422 Unprocessable Entity
        ControlDefinition blockCtrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(orgId).code("BAL_BLOCK").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION").failAction("BLOCK").severity("HIGH")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance"))
                .build();
        when(ctrlDefRepo.findVisibleActiveByControlTypeAndTriggerPoint(orgId, "PREVENTATIVE", "PRE_TRANSITION"))
                .thenReturn(List.of(blockCtrl));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> txService.transition(orgId, processId, "alice", List.of("OPERATOR"), mismatchReq));
        assertEquals(422, ex.getStatusCode().value());
        assertTrue(ex.getReason().contains("BAL_BLOCK"));

        // Verify legacy non-reconciliation control never persists raw PII/secret payload to control_evaluation
        ControlDefinition legacyCtrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(orgId).code("LEGACY_GATE").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION").failAction("BLOCK").severity("HIGH")
                .ruleJsonb(mapper.createObjectNode().put("legacy", true))
                .build();
        when(ctrlDefRepo.findVisibleActiveByControlTypeAndTriggerPoint(orgId, "PREVENTATIVE", "PRE_TRANSITION"))
                .thenReturn(List.of(legacyCtrl));
        java.util.List<ControlEvaluation> savedEvals = new java.util.ArrayList<>();
        when(ctrlEvalRepo.save(any(ControlEvaluation.class))).thenAnswer(inv -> {
            ControlEvaluation ev = inv.getArgument(0);
            if (ev.getId() == null) ev.setId(UuidV7.generate());
            savedEvals.add(ev);
            return ev;
        });
        ProcessTransitionRequest piiReq = new ProcessTransitionRequest(
                "ADVANCE", "CLOSE", null, null, null, null,
                mapper.createObjectNode().put("balance", "480.00").put("apiKey", "sk-secret-999").put("email", "a@b.com"));
        assertThrows(ResponseStatusException.class,
                () -> txService.transition(orgId, processId, "alice", List.of("OPERATOR"), piiReq));
        JsonNode persistedEvidence = savedEvals.get(savedEvals.size() - 1).getEvidenceJsonb();
        assertFalse(persistedEvidence.has("apiKey"), "control_evaluation must never store raw apiKey");
        assertFalse(persistedEvidence.has("email"), "control_evaluation must never store raw email");

        // 2. ROUTE_TO_APPROVAL -> AWAITING_APPROVAL + PENDING_APPROVAL + approval_request created
        ControlDefinition routeCtrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(orgId).code("BAL_APPROVE").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION").failAction("ROUTE_TO_APPROVAL").severity("HIGH")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance"))
                .build();
        UUID approvalId = UUID.randomUUID();
        when(ctrlDefRepo.findVisibleActiveByControlTypeAndTriggerPoint(orgId, "PREVENTATIVE", "PRE_TRANSITION"))
                .thenReturn(List.of(routeCtrl));
        when(approvalSvc.createApprovalRequest(eq(orgId), eq(processId), any(), any(), eq("alice"), eq(1), any(), any(), any(), eq(24)))
                .thenReturn(ApprovalRequest.builder().id(approvalId).build());

        ProcessTransitionResponse routed = txService.transition(orgId, processId, "alice", List.of("OPERATOR"), mismatchReq);
        assertEquals(approvalId, routed.approvalRequestId());
        assertEquals("PENDING_APPROVAL", proc.getControlState());
        assertEquals("BLOCKED_ON_CONTROL", proc.getStatus());
        assertEquals("AWAITING_APPROVAL", prevHop.getStatus());

        // 3. OPEN_EXCEPTION -> transitions allowed, controlState=BREACHED, control_finding opened
        proc.setStatus("RUNNING");
        proc.setControlState("CLEAR");
        prevHop.setStatus("IN_PROGRESS");
        ControlDefinition openExCtrl = ControlDefinition.builder()
                .id(UUID.randomUUID()).orgId(orgId).code("BAL_WARN").version(1)
                .controlType("PREVENTATIVE").triggerPoint("PRE_TRANSITION").failAction("OPEN_EXCEPTION").severity("MEDIUM")
                .ruleJsonb(mapper.createObjectNode().put("ruleType", "BALANCE_MATCH").put("field", "balance"))
                .build();
        when(ctrlDefRepo.findVisibleActiveByControlTypeAndTriggerPoint(orgId, "PREVENTATIVE", "PRE_TRANSITION"))
                .thenReturn(List.of(openExCtrl));
        when(hopRepo.findMaxHopSeq(orgId, processId)).thenReturn(1);
        when(stepRepo.findByProcessDefIdAndStepKey(defId, "CLOSE")).thenReturn(Optional.empty());

        ProcessTransitionResponse warned = txService.transition(orgId, processId, "alice", List.of("OPERATOR"), mismatchReq);
        assertEquals("BREACHED", warned.controlState());
        verify(findingRepo, times(1)).save(any(ControlFinding.class));
    }

    private ControlDefinition control(String code, String ruleType, String refSource, String tolerance) {
        ObjectNode rule = mapper.createObjectNode()
                .put("ruleType", ruleType)
                .put("referenceSource", refSource)
                .put("tolerance", tolerance);
        return ControlDefinition.builder().id(UUID.randomUUID()).code(code).ruleJsonb(rule).build();
    }

    private ProcessHop hop(String stepKey, JsonNode payload) {
        return ProcessHop.builder()
                .id(UuidV7.generate()).stepKey(stepKey).hopSeq(1).attemptNo((short) 1)
                .status("COMPLETED").payloadJsonb(payload).createdAt(OffsetDateTime.now()).build();
    }
}
