package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessSummaryResponse;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionResponse;
import com.kahua.tracker.entity.v2.AuditEvent;
import com.kahua.tracker.entity.v2.ProcessDefinition;
import com.kahua.tracker.entity.v2.ProcessInstance;
import com.kahua.tracker.repository.v2.ProcessDefinitionRepository;
import com.kahua.tracker.repository.v2.ProcessInstanceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BatchIngestServiceTest {

    @Mock private ProcessTransitionService processTransitionService;
    @Mock private ProcessDefinitionRepository processDefinitionRepository;
    @Mock private ProcessInstanceRepository processInstanceRepository;
    @Mock private AuditLedgerService auditLedgerService;

    private BatchIngestService service;

    @BeforeEach
    void setUp() {
        service = new BatchIngestService(
                processTransitionService,
                processDefinitionRepository,
                processInstanceRepository,
                auditLedgerService,
                new ObjectMapper().findAndRegisterModules()
        );
    }

    @Test
    void ingestBatch_spawnsNewProcess_andEmitsBatchCompletedAudit() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID spawnedId = UUID.randomUUID();

        ProcessDefinition globalDef = ProcessDefinition.builder()
                .id(defId).orgId(null).code("USER_LIFECYCLE").version(1).status("PUBLISHED").build();

        when(processDefinitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.empty());
        when(processDefinitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.of(globalDef));
        when(processInstanceRepository.findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(orgId, defId, "user-1"))
                .thenReturn(Optional.empty());
        when(processTransitionService.spawnProcess(
                eq(orgId), eq("USER_LIFECYCLE"), isNull(), isNull(), eq("user-1"),
                eq("auth:user:user-1:INIT"), eq("internal-service"), isNull(), eq("internal-service"), eq(List.of("SERVICE"))))
                .thenReturn(new ProcessSummaryResponse(
                        spawnedId, orgId, defId, "user-1", spawnedId, null, null, (short) 0,
                        "root", "ACTIVE", "CLEAR", "internal-service", "CREATED", 0, 5, 0, 0,
                        null, OffsetDateTime.now(), null, null, OffsetDateTime.now(), OffsetDateTime.now()));

        IngestEventItem item = new IngestEventItem(
                "auth:user:user-1:INIT", "USER_LIFECYCLE", "user-1",
                null, null, "CREATED", "CREATE", null, null, null, null, null, null, null);

        IngestAcceptedResponse resp = service.ingestBatch(orgId, "internal-service", List.of(item));

        assertEquals(1, resp.acceptedCount());
        assertEquals("ACCEPTED", resp.status());
        verify(processTransitionService, never()).transition(any(), any(), any(), any(), any());
        verify(auditLedgerService).recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("BATCH_COMPLETED"), eq("INGEST_BATCH"), eq(resp.batchId().toString()),
                isNull(), isNull(), isNull(), isNull(), isNull(), eq(resp.batchId().toString()),
                eq("INGEST_BATCH"), isNull(), eq("ALLOWED"), isNull(), any());
    }

    @Test
    void ingestBatch_appendsHopToExistingProcess_byExternalId() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID existingId = UUID.randomUUID();

        ProcessDefinition def = ProcessDefinition.builder()
                .id(defId).orgId(orgId).code("USER_LIFECYCLE").version(1).status("PUBLISHED").build();
        ProcessInstance existing = ProcessInstance.builder()
                .id(existingId).orgId(orgId).processDefId(defId).externalId("user-1").status("ACTIVE").build();

        when(processDefinitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.of(def));
        when(processInstanceRepository.findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(orgId, defId, "user-1"))
                .thenReturn(Optional.of(existing));
        when(processTransitionService.transition(eq(orgId), eq(existingId), eq("internal-service"), eq(List.of("SERVICE")), any()))
                .thenReturn(new ProcessTransitionResponse(existingId, "ACTIVE", "CLEAR", "ACTIVATED", UUID.randomUUID(), null, "ok"));

        IngestEventItem item = new IngestEventItem(
                "auth:user:user-1:ACTIVATED:v1", "USER_LIFECYCLE", "user-1",
                null, null, "ACTIVATED", "ADVANCE", null, null, null, null, null, null, null);

        IngestAcceptedResponse resp = service.ingestBatch(orgId, "internal-service", List.of(item));

        assertEquals(1, resp.acceptedCount());
        verify(processTransitionService, never()).spawnProcess(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        ArgumentCaptor<ProcessTransitionRequest> reqCaptor = ArgumentCaptor.forClass(ProcessTransitionRequest.class);
        verify(processTransitionService).transition(eq(orgId), eq(existingId), eq("internal-service"), eq(List.of("SERVICE")), reqCaptor.capture());
        assertEquals("ADVANCE", reqCaptor.getValue().action());
        assertEquals("ACTIVATED", reqCaptor.getValue().targetStepKey());
    }

    @Test
    void ingestBatch_resolvesParentProcess_byDefCodeAndExternalId() {
        UUID orgId = UUID.randomUUID();
        UUID childDefId = UUID.randomUUID();
        UUID parentDefId = UUID.randomUUID();
        UUID parentProcId = UUID.randomUUID();
        UUID spawnedChildId = UUID.randomUUID();

        ProcessDefinition childDef = ProcessDefinition.builder()
                .id(childDefId).orgId(null).code("MATCH_LIFECYCLE").version(1).status("PUBLISHED").build();
        ProcessDefinition parentDef = ProcessDefinition.builder()
                .id(parentDefId).orgId(null).code("BRACKET_LIFECYCLE").version(1).status("PUBLISHED").build();
        ProcessInstance parentProc = ProcessInstance.builder()
                .id(parentProcId).orgId(orgId).processDefId(parentDefId).externalId("bracket-9").status("ACTIVE").build();

        when(processDefinitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(eq(orgId), anyString(), eq("PUBLISHED")))
                .thenReturn(Optional.empty());
        when(processDefinitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("MATCH_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.of(childDef));
        when(processDefinitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("BRACKET_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.of(parentDef));
        when(processInstanceRepository.findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(orgId, childDefId, "match-42"))
                .thenReturn(Optional.empty());
        when(processInstanceRepository.findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(orgId, parentDefId, "bracket-9"))
                .thenReturn(Optional.of(parentProc));
        when(processTransitionService.spawnProcess(
                eq(orgId), eq("MATCH_LIFECYCLE"), eq(parentProcId), isNull(), eq("match-42"),
                anyString(), anyString(), isNull(), anyString(), eq(List.of("SERVICE"))))
                .thenReturn(new ProcessSummaryResponse(
                        spawnedChildId, orgId, childDefId, "match-42", parentProcId, parentProcId, null, (short) 1,
                        "root.child", "ACTIVE", "CLEAR", "internal-service", "SCHEDULED", 0, 5, 0, 0,
                        null, OffsetDateTime.now(), null, null, OffsetDateTime.now(), OffsetDateTime.now()));

        IngestEventItem item = new IngestEventItem(
                "ringside:match:match-42:INIT", "MATCH_LIFECYCLE", "match-42",
                null, null, "SCHEDULED", "CREATE", null, null, null, null, null,
                "BRACKET_LIFECYCLE", "bracket-9");

        IngestAcceptedResponse resp = service.ingestBatch(orgId, "internal-service", List.of(item));

        assertEquals(1, resp.acceptedCount());
        verify(processTransitionService).spawnProcess(
                eq(orgId), eq("MATCH_LIFECYCLE"), eq(parentProcId), isNull(), eq("match-42"),
                eq("ringside:match:match-42:INIT"), anyString(), isNull(), anyString(), eq(List.of("SERVICE")));
    }

    @Test
    void ingestBatch_emitsDeadLetter_whenItemFails() {
        UUID orgId = UUID.randomUUID();
        when(processDefinitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "UNKNOWN_DEF", "PUBLISHED"))
                .thenReturn(Optional.empty());
        when(processDefinitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("UNKNOWN_DEF", "PUBLISHED"))
                .thenReturn(Optional.empty());
        when(processTransitionService.spawnProcess(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("No published process definition"));

        IngestEventItem item = new IngestEventItem(
                "bad:item:1:INIT", "UNKNOWN_DEF", "ext-1",
                null, null, "INIT", "CREATE", null, null, null, null, null, null, null);

        IngestAcceptedResponse resp = service.ingestBatch(orgId, "internal-service", List.of(item));

        assertEquals(0, resp.acceptedCount());
        assertEquals("FAILED", resp.status());
        verify(auditLedgerService).recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("DEAD_LETTER"), eq("INGEST_BATCH"), eq(resp.batchId().toString()),
                isNull(), isNull(), isNull(), isNull(), isNull(), eq(resp.batchId().toString()),
                eq("INGEST_FAILED"), isNull(), eq("BREACH"), isNull(), any());
    }

    @Test
    void ingestAudit_delegatesToAuditLedgerService() {
        UUID orgId = UUID.randomUUID();
        UUID savedId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();

        when(auditLedgerService.recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("ACCOUNT_LOCKED"), eq("USER_ACCOUNT"), eq("user-99"),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                eq("MAX_ATTEMPTS"), isNull(), eq("BREACH"), isNull(), isNull()))
                .thenReturn(AuditEvent.builder()
                        .id(savedId).orgId(orgId).action("ACCOUNT_LOCKED")
                        .entityType("USER_ACCOUNT").entityId("user-99")
                        .outcome("BREACH").occurredAt(now).build());

        AuditIngestRequest req = new AuditIngestRequest(
                "auth:audit:user:99:LOCK", "ACCOUNT_LOCKED", "USER_ACCOUNT", "user-99",
                null, null, null, null, null, null, null, null, null,
                "MAX_ATTEMPTS", null, "BREACH", null, null);

        AuditIngestResponse resp = service.ingestAudit(orgId, "internal-service", "SERVICE", List.of("SERVICE"), req);

        assertEquals(savedId, resp.id());
        assertEquals("ACCOUNT_LOCKED", resp.action());
        assertEquals("BREACH", resp.outcome());
    }

    @Test
    void ingestAudit_linksToProcessInstance_whenDefCodeAndExternalIdMatch() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID procId = UUID.randomUUID();
        UUID rootProcId = UUID.randomUUID();
        UUID parentProcId = UUID.randomUUID();
        UUID savedId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();

        ProcessDefinition def = ProcessDefinition.builder()
                .id(defId).orgId(null).code("USER_LIFECYCLE").version(1).status("PUBLISHED").build();
        ProcessInstance inst = ProcessInstance.builder()
                .id(procId).orgId(orgId).processDefId(defId).externalId("user-42")
                .rootProcessId(rootProcId).parentProcessId(parentProcId).status("ACTIVE").build();

        when(processDefinitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.empty());
        when(processDefinitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.of(def));
        when(processInstanceRepository.findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(orgId, defId, "user-42"))
                .thenReturn(Optional.of(inst));
        when(auditLedgerService.recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("USER_LOGIN_SUCCEEDED"), eq("SECURITY_SESSION"), eq("user-42"),
                eq(procId), eq(rootProcId), eq(parentProcId), isNull(), isNull(), isNull(),
                eq("USER_LOGIN_SUCCEEDED"), isNull(), eq("SUCCESS"), isNull(), isNull()))
                .thenReturn(AuditEvent.builder()
                        .id(savedId).orgId(orgId).action("USER_LOGIN_SUCCEEDED")
                        .entityType("SECURITY_SESSION").entityId("user-42")
                        .processId(procId).rootProcessId(rootProcId).parentProcessId(parentProcId)
                        .outcome("SUCCESS").occurredAt(now).build());

        AuditIngestRequest req = new AuditIngestRequest(
                "auth:audit:SECURITY_SESSION:user-42:USER_LOGIN_SUCCEEDED:1",
                "USER_LOGIN_SUCCEEDED", "SECURITY_SESSION", "user-42",
                null, null, null, null, null, null, null, null, null,
                "USER_LOGIN_SUCCEEDED", null, "SUCCESS", null, null,
                "USER_LIFECYCLE", "user-42");

        AuditIngestResponse resp = service.ingestAudit(orgId, "internal-service", "SERVICE", List.of("SERVICE"), req);

        assertEquals(savedId, resp.id());
        verify(auditLedgerService).recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("USER_LOGIN_SUCCEEDED"), eq("SECURITY_SESSION"), eq("user-42"),
                eq(procId), eq(rootProcId), eq(parentProcId), isNull(), isNull(), isNull(),
                eq("USER_LOGIN_SUCCEEDED"), isNull(), eq("SUCCESS"), isNull(), isNull());
    }

    @Test
    void ingestAudit_leavesProcessLinksNull_whenDefCodeAndExternalIdDoNotMatch() {
        UUID orgId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID savedId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();

        ProcessDefinition def = ProcessDefinition.builder()
                .id(defId).orgId(null).code("USER_LIFECYCLE").version(1).status("PUBLISHED").build();

        when(processDefinitionRepository.findFirstByOrgIdAndCodeAndStatusOrderByVersionDesc(orgId, "USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.empty());
        when(processDefinitionRepository.findFirstByOrgIdIsNullAndCodeAndStatusOrderByVersionDesc("USER_LIFECYCLE", "PUBLISHED"))
                .thenReturn(Optional.of(def));
        when(processInstanceRepository.findFirstByOrgIdAndProcessDefIdAndExternalIdOrderByCreatedAtDesc(orgId, defId, "missing-user"))
                .thenReturn(Optional.empty());
        when(auditLedgerService.recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("USER_LOGIN_FAILED"), eq("SECURITY_SESSION"), eq("missing-user"),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                eq("INVALID_CREDENTIALS"), isNull(), eq("FAILURE"), isNull(), isNull()))
                .thenReturn(AuditEvent.builder()
                        .id(savedId).orgId(orgId).action("USER_LOGIN_FAILED")
                        .entityType("SECURITY_SESSION").entityId("missing-user")
                        .outcome("FAILURE").occurredAt(now).build());

        AuditIngestRequest req = new AuditIngestRequest(
                "auth:audit:SECURITY_SESSION:missing-user:USER_LOGIN_FAILED:1",
                "USER_LOGIN_FAILED", "SECURITY_SESSION", "missing-user",
                null, null, null, null, null, null, null, null, null,
                "INVALID_CREDENTIALS", null, "FAILURE", null, null,
                "USER_LIFECYCLE", "missing-user");

        AuditIngestResponse resp = service.ingestAudit(orgId, "internal-service", "SERVICE", List.of("SERVICE"), req);

        assertEquals(savedId, resp.id());
        verify(auditLedgerService).recordEvent(
                eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")),
                eq("USER_LOGIN_FAILED"), eq("SECURITY_SESSION"), eq("missing-user"),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                eq("INVALID_CREDENTIALS"), isNull(), eq("FAILURE"), isNull(), isNull());
    }
}
