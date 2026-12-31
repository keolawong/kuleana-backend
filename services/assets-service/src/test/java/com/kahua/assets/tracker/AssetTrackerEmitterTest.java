package com.kahua.assets.tracker;

import com.kahua.assets.entity.CashBank;
import com.kahua.assets.entity.CreditReport;
import com.kahua.assets.entity.Device;
import com.kahua.assets.entity.Gate;
import com.kahua.assets.entity.GateCaptain;
import com.kahua.assets.entity.Operation;
import com.kahua.assets.entity.Shift;
import com.kahua.assets.entity.TicketBook;
import com.kahua.assets.tracker.TrackerEventDtos.AuditIngestRequest;
import com.kahua.assets.tracker.TrackerEventDtos.IngestEventItem;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class AssetTrackerEmitterTest {

    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String SERVICE_KEY = "test-internal-service-key-1234";

    private static ExecutorService directExecutor() {
        return new java.util.concurrent.AbstractExecutorService() {
            private volatile boolean shutdown;
            @Override public void shutdown() { shutdown = true; }
            @Override public List<Runnable> shutdownNow() { shutdown = true; return List.of(); }
            @Override public boolean isShutdown() { return shutdown; }
            @Override public boolean isTerminated() { return shutdown; }
            @Override public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) { return true; }
            @Override public void execute(Runnable command) { command.run(); }
        };
    }

    @Test
    void client_sendsSingleEventWithHeadersAndScrubsPii() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), true, SERVICE_KEY, directExecutor());

        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/events"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header(TrackerEventClient.HEADER_INTERNAL_SERVICE_KEY, SERVICE_KEY))
                .andExpect(header(TrackerEventClient.HEADER_ORG_ID, ORG_ID.toString()))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.idempotencyKey").value("assets:cash_bank:cb-1:INIT"))
                .andExpect(jsonPath("$.processDefCode").value("ASSET_LIFECYCLE"))
                .andExpect(jsonPath("$.payload.what.entityId").value("cb-1"))
                .andExpect(jsonPath("$.payload.delta.after.firstName").doesNotExist())
                .andExpect(jsonPath("$.payload.delta.after.email").doesNotExist())
                .andExpect(jsonPath("$.payload.delta.after.notes").doesNotExist())
                .andExpect(jsonPath("$.payload.delta.after.captainName").doesNotExist())
                .andRespond(withStatus(org.springframework.http.HttpStatus.ACCEPTED));

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", "AVAILABLE");
        after.put("firstName", "Alice");
        after.put("email", "alice@example.com");
        after.put("notes", "secret note");
        after.put("captainName", "Bob Smith");

        IngestEventItem item = new IngestEventItem(
                "assets:cash_bank:cb-1:INIT",
                "ASSET_LIFECYCLE",
                "cb-1",
                null,
                null,
                "CREATED",
                "START",
                "AVAILABLE",
                "system",
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                Map.of("what", Map.of("entityId", "cb-1"), "delta", Map.of("after", after)),
                null,
                null
        );

        client.emitEvent(ORG_ID, item);
        server.verify();
    }

    @Test
    void client_bulkBatchesIntoChunksOfMax500() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), true, SERVICE_KEY, directExecutor());

        // Expect 2 POSTs: 500 items + 50 items
        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/events/bulk"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header(TrackerEventClient.HEADER_INTERNAL_SERVICE_KEY, SERVICE_KEY))
                .andExpect(header(TrackerEventClient.HEADER_ORG_ID, ORG_ID.toString()))
                .andExpect(jsonPath("$.events.length()").value(500))
                .andRespond(withStatus(org.springframework.http.HttpStatus.ACCEPTED));

        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/events/bulk"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header(TrackerEventClient.HEADER_INTERNAL_SERVICE_KEY, SERVICE_KEY))
                .andExpect(header(TrackerEventClient.HEADER_ORG_ID, ORG_ID.toString()))
                .andExpect(jsonPath("$.events.length()").value(50))
                .andRespond(withStatus(org.springframework.http.HttpStatus.ACCEPTED));

        List<IngestEventItem> items = new ArrayList<>();
        for (int i = 0; i < 550; i++) {
            items.add(new IngestEventItem(
                    "assets:ticket_book:tb-" + i + ":INIT",
                    "ASSET_LIFECYCLE",
                    "tb-" + i,
                    null, null, "CREATED", "START", "AVAILABLE",
                    "system", null, OffsetDateTime.now(ZoneOffset.UTC),
                    Map.of("scanCode", "TB-" + i), null, null
            ));
        }

        client.emitBulkEvents(ORG_ID, items);
        server.verify();
    }

    @Test
    void client_swallowsServerErrorsNonBlockingly() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), true, SERVICE_KEY, directExecutor());

        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/events"))
                .andRespond(withServerError());
        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/audit"))
                .andRespond(withServerError());

        assertDoesNotThrow(() -> client.emitEvent(ORG_ID, new IngestEventItem(
                "k1", "ASSET_LIFECYCLE", "id-1", null, null, "CREATED", "START",
                "AVAILABLE", "system", null, OffsetDateTime.now(ZoneOffset.UTC), Map.of(), null, null
        )));
        assertDoesNotThrow(() -> client.emitAudit(ORG_ID, new AuditIngestRequest(
                "a1", "OPERATION_CONFIG_CHANGED", "ASSET_OPERATIONS", "op-1",
                "system", "USER", List.of(), null, null, null, null,
                "corr-1", null, "UPDATE", null, "SUCCESS", null, Map.of("isActive", true)
        )));

        server.verify();
    }

    @Test
    void client_disabledSendsNothing() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), false, SERVICE_KEY, directExecutor());

        client.emitEvent(ORG_ID, new IngestEventItem(
                "k1", "ASSET_LIFECYCLE", "id-1", null, null, "CREATED", "START",
                "AVAILABLE", "system", null, OffsetDateTime.now(ZoneOffset.UTC), Map.of(), null, null
        ));
        server.verify();
    }

    @Test
    void client_normalizesLegacyApiBaseUrl() {
        assertEquals("http://tracker-service:8082", TrackerEventClient.normalizeServiceBaseUrl("http://tracker-service:8082/"));
        assertEquals("http://localhost:8080", TrackerEventClient.normalizeServiceBaseUrl("http://localhost:8080/api"));
        assertEquals("http://localhost:8080", TrackerEventClient.normalizeServiceBaseUrl("http://localhost:8080/api/"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void emitter_emitsZeroBalanceCreditReportSlip() {
        TrackerEventClient mockClient = mock(TrackerEventClient.class);
        AssetTrackerEmitter emitter = new AssetTrackerEmitter(mockClient);

        Operation op = new Operation();
        op.setOperationId(UUID.randomUUID());
        op.setOrgId(ORG_ID);

        CreditReport cr = new CreditReport();
        UUID crId = UUID.randomUUID();
        cr.setCreditReportId(crId);
        cr.setTotalAmount(new BigDecimal("0.00"));
        cr.setOperation(op);

        emitter.emitCreditReportSubmitted(cr);

        ArgumentCaptor<IngestEventItem> captor = ArgumentCaptor.forClass(IngestEventItem.class);
        verify(mockClient).emitEvent(eq(ORG_ID), captor.capture());

        IngestEventItem item = captor.getValue();
        assertEquals("CREDIT_REPORT_LIFECYCLE", item.processDefCode());
        assertEquals("SUBMITTED", item.stepKey());
        assertEquals("assets:credit_report:" + crId + ":INIT", item.idempotencyKey());
        Map<String, Object> delta = (Map<String, Object>) item.payload().get("delta");
        Map<String, Object> after = (Map<String, Object>) delta.get("after");
        assertEquals(true, after.get("zeroBalance"));
        assertEquals(0, new BigDecimal("0.00").compareTo((BigDecimal) after.get("totalAmount")));
        Map<String, Object> why = (Map<String, Object>) item.payload().get("why");
        assertEquals("ZERO_BALANCE_SLIP_SUBMITTED", why.get("reasonCode"));
    }

    @Test
    void emitter_emitsDeviceCascadeEditAndTicketBookActionChild() {
        TrackerEventClient mockClient = mock(TrackerEventClient.class);
        AssetTrackerEmitter emitter = new AssetTrackerEmitter(mockClient);

        Device d = new Device();
        UUID dId = UUID.randomUUID();
        d.setId(dId);
        d.setOrgId(ORG_ID);
        d.setDeviceId("DEV-NEW");
        d.setDeviceNumber("10");
        d.setIsActive(true);

        emitter.emitDeviceUpdated(d, true, "DEV-OLD", List.of("deviceId"), "evt-1");

        ArgumentCaptor<IngestEventItem> deviceCaptor = ArgumentCaptor.forClass(IngestEventItem.class);
        verify(mockClient).emitEvent(eq(ORG_ID), deviceCaptor.capture());
        assertEquals("DEVICE_LIFECYCLE", deviceCaptor.getValue().processDefCode());
        assertEquals("DEVICE_ID_CASCADE_EDITED", deviceCaptor.getValue().stepKey());

        Operation op = new Operation();
        op.setOrgId(ORG_ID);
        TicketBook tb = new TicketBook();
        UUID tbId = UUID.randomUUID();
        tb.setTicketBookId(tbId);
        tb.setOperation(op);
        tb.setStartNum(101);
        tb.setEndNum(200);

        emitter.emitTicketBookCascadeEdited(tb, List.of("startNum"), Map.of("startNum", 100), Map.of("startNum", 101), "evt-2");

        ArgumentCaptor<IngestEventItem> tbCaptor = ArgumentCaptor.forClass(IngestEventItem.class);
        verify(mockClient, times(2)).emitEvent(eq(ORG_ID), tbCaptor.capture());
        IngestEventItem child = tbCaptor.getAllValues().get(1);
        assertEquals("ASSET_ACTION", child.processDefCode());
        assertEquals("ASSET_LIFECYCLE", child.parentProcessDefCode());
        assertEquals(tbId.toString(), child.parentExternalId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void emitter_captainAssignedAuditOmitsCaptainNamePii() {
        TrackerEventClient mockClient = mock(TrackerEventClient.class);
        AssetTrackerEmitter emitter = new AssetTrackerEmitter(mockClient);

        Operation op = new Operation();
        op.setOperationId(UUID.randomUUID());
        op.setOrgId(ORG_ID);
        Gate gate = new Gate();
        gate.setGateId(UUID.randomUUID());
        gate.setOperation(op);
        Shift shift = new Shift();
        shift.setShiftId(UUID.randomUUID());
        shift.setOperation(op);

        GateCaptain captain = new GateCaptain();
        captain.setGateCaptainId(UUID.randomUUID());
        captain.setCaptainName("Jane Doe Sensitive");
        captain.setOperation(op);
        captain.setGate(gate);
        captain.setShift(shift);

        emitter.auditCaptainAssigned(captain, "CREATE");

        ArgumentCaptor<AuditIngestRequest> captor = ArgumentCaptor.forClass(AuditIngestRequest.class);
        verify(mockClient).emitAudit(eq(ORG_ID), captor.capture());
        AuditIngestRequest req = captor.getValue();
        assertEquals("CAPTAIN_ASSIGNED", req.action());
        assertEquals("ASSET_OPERATIONS", req.entityType());
        assertFalse(req.after().toString().contains("Jane Doe"));
        Map<String, Object> delta = (Map<String, Object>) req.after().get("delta");
        Map<String, Object> after = (Map<String, Object>) delta.get("after");
        assertFalse(after.containsKey("captainName"));
        assertEquals(gate.getGateId().toString(), after.get("gateId"));
    }

    @Test
    void emitter_mapsCashBankLifecycleStepsAccurately() {
        assertEquals("RETURNED_UNUSED", AssetTrackerEmitter.resolveAssetStepKey("ASSIGNED", "Returned Unused", false, false, List.of("status")));
        assertEquals("RETURNED", AssetTrackerEmitter.resolveAssetStepKey("ASSIGNED", "Returned", false, false, List.of("status")));
        assertEquals("RECONCILED", AssetTrackerEmitter.resolveAssetStepKey("RETURNED", "Reconciled", false, false, List.of("status")));
        assertEquals("DAMAGED", AssetTrackerEmitter.resolveAssetStepKey("AVAILABLE", "Damaged", false, false, List.of("status")));
        assertEquals("UNASSIGNED", AssetTrackerEmitter.resolveAssetStepKey("ASSIGNED", "AVAILABLE", false, false, List.of("status")));
        assertEquals("ASSIGNED_TO_SELLER", AssetTrackerEmitter.resolveAssetStepKey("AVAILABLE", "ASSIGNED", true, true, List.of("status", "personStickerId")));
        assertEquals("DEPLOYED_TO_GATE", AssetTrackerEmitter.resolveAssetStepKey("AVAILABLE", "ASSIGNED", false, true, List.of("status", "gateId")));
    }

    @Test
    void emitter_bulkCashBanksRouteThroughBulkEndpoint() {
        TrackerEventClient mockClient = mock(TrackerEventClient.class);
        AssetTrackerEmitter emitter = new AssetTrackerEmitter(mockClient);

        Operation op = new Operation();
        op.setOrgId(ORG_ID);
        CashBank cb1 = new CashBank();
        cb1.setCashBankId(UUID.randomUUID());
        cb1.setOperation(op);
        cb1.setBankName("B-1");
        CashBank cb2 = new CashBank();
        cb2.setCashBankId(UUID.randomUUID());
        cb2.setOperation(op);
        cb2.setBankName("B-2");

        emitter.emitCashBanksCreatedBulk(List.of(cb1, cb2));

        ArgumentCaptor<List<IngestEventItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(mockClient).emitBulkEvents(eq(ORG_ID), captor.capture());
        assertEquals(2, captor.getValue().size());
    }
}
