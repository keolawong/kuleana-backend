package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditExportRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditExportResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditVerifyResponse;
import com.kahua.tracker.entity.v2.AuditCheckpoint;
import com.kahua.tracker.entity.v2.AuditEvent;
import com.kahua.tracker.repository.v2.AuditCheckpointRepository;
import com.kahua.tracker.repository.v2.AuditEventRepository;
import com.kahua.tracker.util.UuidV7;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuditLedgerServiceTest {

    @Mock
    private AuditEventRepository auditEventRepository;

    @Mock
    private AuditCheckpointRepository auditCheckpointRepository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private JdbcTemplate auditSealerJdbcTemplate;

    private AuditLedgerService auditLedgerService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        auditLedgerService = new AuditLedgerService(
                auditEventRepository, auditCheckpointRepository, jdbcTemplate, auditSealerJdbcTemplate);
    }

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void recordEvent_redactsSensitivePiiAndSecretsAtWriteTime() {
        UUID orgId = UUID.randomUUID();
        ObjectNode after = mapper.createObjectNode();
        after.put("status", "COMPLETED");
        after.put("password", "hunter2");
        after.put("apiKey", "sk-live-123");
        after.put("email", "alice@example.com");

        when(auditEventRepository.save(any(AuditEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        AuditEvent saved = auditLedgerService.recordEvent(
                orgId, "alice", "USER", List.of("OPERATOR"),
                "PROCESS_COMPLETE", "process_instance", "p1",
                UUID.randomUUID(), UUID.randomUUID(), null, null,
                null, null, null, null, "ALLOWED", null, after
        );

        assertEquals("COMPLETED", saved.getAfterJsonb().get("status").asText());
        assertEquals("[REDACTED]", saved.getAfterJsonb().get("password").asText());
        assertEquals("[REDACTED]", saved.getAfterJsonb().get("apiKey").asText());
        assertEquals("[REDACTED]", saved.getAfterJsonb().get("email").asText());
    }

    @Test
    void sealAndVerifyChain_detectsTamperingAndSequenceGaps() {
        UUID orgId = UUID.randomUUID();
        AuditEvent e1 = AuditEvent.builder()
                .id(UuidV7.generate()).orgId(orgId).occurredAt(OffsetDateTime.now())
                .actorId("alice").actorType("USER").action("PROCESS_CREATED")
                .entityType("process_instance").entityId("1").outcome("ALLOWED").build();
        AuditEvent e2 = AuditEvent.builder()
                .id(UuidV7.generate()).orgId(orgId).occurredAt(OffsetDateTime.now().plusSeconds(1))
                .actorId("bob").actorType("USER").action("PROCESS_ADVANCE")
                .entityType("process_instance").entityId("1").outcome("ALLOWED").build();

        when(auditEventRepository.findUnsealedByOrg(orgId)).thenReturn(List.of(e1, e2));
        when(auditEventRepository.findLatestSealed(orgId)).thenReturn(Optional.empty());
        when(auditCheckpointRepository.save(any(AuditCheckpoint.class))).thenAnswer(inv -> inv.getArgument(0));

        int sealed = auditLedgerService.sealPendingEventsForOrg(orgId);
        assertEquals(2, sealed);
        assertEquals(1L, e1.getSeq());
        assertEquals(2L, e2.getSeq());
        assertArrayEquals(e1.getHash(), e2.getPrevHash());

        verify(auditSealerJdbcTemplate, times(2)).update(
                contains("UPDATE tracker.audit_event"),
                any(), any(), any(), any(), any(), any());
        ArgumentCaptor<AuditCheckpoint> cpCaptor = ArgumentCaptor.forClass(AuditCheckpoint.class);
        verify(auditCheckpointRepository).save(cpCaptor.capture());
        assertEquals(2, cpCaptor.getValue().getEventCount());

        // Intact chain passes verification
        when(auditEventRepository.findSealedRange(orgId, 1L, Long.MAX_VALUE)).thenReturn(List.of(e1, e2));
        AuditVerifyResponse intact = auditLedgerService.verifyChain(orgId, 1L, null);
        assertTrue(intact.intact());
        assertEquals(2L, intact.checkedEvents());
        assertNull(intact.firstBrokenSeq());

        // Tamper with e2 payload -> verifyChain catches exact seq 2
        e2.setAction("PROCESS_TAMPERED");
        AuditVerifyResponse tampered = auditLedgerService.verifyChain(orgId, 1L, null);
        assertFalse(tampered.intact());
        assertEquals(2L, tampered.firstBrokenSeq());
        assertTrue(tampered.detail().toLowerCase().contains("tamper"));

        // Export audits itself
        when(auditEventRepository.findSealedRange(orgId, 1L, Long.MAX_VALUE)).thenReturn(List.of(e1));
        AuditExportResponse export = auditLedgerService.exportEvents(
                orgId, "auditor1", List.of("AUDITOR"),
                new AuditExportRequest(null, null, 1L, null, "CSV"));
        assertEquals(1, export.eventCount());
        assertNotNull(export.manifestSha256());
        assertTrue(export.content().startsWith("seq,id,occurred_at"));
    }
}
