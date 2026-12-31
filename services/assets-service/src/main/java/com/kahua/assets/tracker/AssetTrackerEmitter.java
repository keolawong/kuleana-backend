package com.kahua.assets.tracker;

import com.kahua.assets.entity.CashBank;
import com.kahua.assets.entity.CreditReport;
import com.kahua.assets.entity.Device;
import com.kahua.assets.entity.Gate;
import com.kahua.assets.entity.GateCaptain;
import com.kahua.assets.entity.Operation;
import com.kahua.assets.entity.Shift;
import com.kahua.assets.entity.TicketBook;
import com.kahua.assets.security.AssetTenantUtil;
import com.kahua.assets.tracker.TrackerEventDtos.AuditIngestRequest;
import com.kahua.assets.tracker.TrackerEventDtos.IngestEventItem;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Domain-typed tracker event emitter for assets-service (Wave 2).
 * Produces deterministic idempotency keys and canonical Who/What/When/Delta/Why
 * payloads with zero raw PII (opaque UUIDs and scan codes only).
 */
@Component
public class AssetTrackerEmitter {

    public static final String SOURCE_SERVICE = "assets-service";

    public static final String PROC_OPERATION_LIFECYCLE = "OPERATION_LIFECYCLE";
    public static final String PROC_ASSET_LIFECYCLE = "ASSET_LIFECYCLE";
    public static final String PROC_ASSET_ACTION = "ASSET_ACTION";
    public static final String PROC_CREDIT_REPORT_LIFECYCLE = "CREDIT_REPORT_LIFECYCLE";
    public static final String PROC_DEVICE_LIFECYCLE = "DEVICE_LIFECYCLE";

    private static final UUID DEFAULT_ORG_ID = UUID.fromString("b0000000-0000-0000-0000-000000000002");

    private final TrackerEventClient client;

    public AssetTrackerEmitter(TrackerEventClient client) {
        this.client = client;
    }

    // =========================================================================
    // Operation (OPERATION_LIFECYCLE) — root timeline for operation-scoped assets
    // =========================================================================

    public void emitOperationCreated(Operation op) {
        if (op == null || op.getOperationId() == null) {
            return;
        }
        UUID orgId = op.getOrgId() != null ? op.getOrgId() : DEFAULT_ORG_ID;
        String id = op.getOperationId().toString();

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("operationId", id);
        after.put("orgId", orgId.toString());
        putIfNotNull(after, "isActive", op.getIsActive());
        putIfNotNull(after, "startDate", op.getStartDate() != null ? op.getStartDate().toString() : null);
        putIfNotNull(after, "endDate", op.getEndDate() != null ? op.getEndDate().toString() : null);
        putIfNotNull(after, "ticketPrice", op.getTicketPrice());
        putIfNotNull(after, "ccFee", op.getCcFee());
        putIfNotNull(after, "ccFeeType", op.getCcFeeType());

        Map<String, Object> payload = canonicalPayload(
                "OPERATION",
                id,
                "Operation created",
                new ArrayList<>(after.keySet()),
                Map.of(),
                after,
                "OPERATION_CREATED",
                id
        );

        client.emitEvent(orgId, new IngestEventItem(
                initKey("operation", id),
                PROC_OPERATION_LIFECYCLE,
                id,
                null,
                null,
                "CREATED",
                "START",
                Boolean.TRUE.equals(op.getIsActive()) ? "ACTIVE" : "DRAFT",
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                null,
                null
        ));
    }

    public void emitOperationUpdated(
            Operation op,
            Boolean previousIsActive,
            List<String> changedFields,
            String eventId
    ) {
        if (op == null || op.getOperationId() == null) {
            return;
        }
        UUID orgId = op.getOrgId() != null ? op.getOrgId() : DEFAULT_ORG_ID;
        String id = op.getOperationId().toString();
        String stepKey = resolveOperationStepKey(previousIsActive, op.getIsActive());

        Map<String, Object> before = new LinkedHashMap<>();
        putIfNotNull(before, "isActive", previousIsActive);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("operationId", id);
        putIfNotNull(after, "isActive", op.getIsActive());

        Map<String, Object> payload = canonicalPayload(
                "OPERATION",
                id,
                "Operation " + stepKey.toLowerCase(Locale.ROOT),
                changedFields != null ? changedFields : List.of(),
                before,
                after,
                stepKey,
                id
        );

        String status;
        if ("COMPLETED".equals(stepKey)) {
            status = "COMPLETED";
        } else if (Boolean.TRUE.equals(op.getIsActive())) {
            status = "ACTIVE";
        } else {
            status = "INACTIVE";
        }

        client.emitEvent(orgId, new IngestEventItem(
                hopKey("operation", id, stepKey, eventId),
                PROC_OPERATION_LIFECYCLE,
                id,
                null,
                null,
                stepKey,
                "COMPLETED".equals(stepKey) ? "COMPLETE" : "ADVANCE",
                status,
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                null,
                null
        ));
    }

    static String resolveOperationStepKey(Boolean previousIsActive, Boolean currentIsActive) {
        if (!Boolean.TRUE.equals(previousIsActive) && Boolean.TRUE.equals(currentIsActive)) {
            return "ACTIVATED";
        }
        if (Boolean.TRUE.equals(previousIsActive) && Boolean.FALSE.equals(currentIsActive)) {
            return "COMPLETED";
        }
        return "CONFIGURED";
    }

    // =========================================================================
    // CashBank (ASSET_LIFECYCLE)
    // =========================================================================

    public void emitCashBankCreated(CashBank cb) {
        if (cb == null || cb.getCashBankId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(cb.getOperation(), cb.getShift(), cb.getGate());
        client.emitEvent(orgId, buildCashBankCreatedItem(cb));
    }

    public void emitCashBanksCreatedBulk(List<CashBank> cashBanks) {
        if (cashBanks == null || cashBanks.isEmpty()) {
            return;
        }
        Map<UUID, List<IngestEventItem>> byOrg = new LinkedHashMap<>();
        for (CashBank cb : cashBanks) {
            if (cb == null || cb.getCashBankId() == null) {
                continue;
            }
            UUID orgId = resolveOrgId(cb.getOperation(), cb.getShift(), cb.getGate());
            byOrg.computeIfAbsent(orgId, ignored -> new ArrayList<>()).add(buildCashBankCreatedItem(cb));
        }
        byOrg.forEach(client::emitBulkEvents);
    }

    public void emitCashBankUpdated(
            CashBank cb,
            String beforeStatus,
            List<String> changedFields,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String eventId
    ) {
        if (cb == null || cb.getCashBankId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(cb.getOperation(), cb.getShift(), cb.getGate());
        String stepKey = resolveAssetStepKey(beforeStatus, cb.getStatus(), cb.getPerson() != null, cb.getGate() != null, changedFields);
        String id = cb.getCashBankId().toString();
        String key = hopKey("cash_bank", id, stepKey, eventId);
        String handoffTo = cb.getPerson() != null && cb.getPerson().getPersonId() != null
                ? cb.getPerson().getPersonId().toString()
                : (cb.getGate() != null && cb.getGate().getGateId() != null ? cb.getGate().getGateId().toString() : null);

        Map<String, Object> payload = canonicalPayload(
                "CASH_BANK",
                id,
                "CashBank " + stepKey.toLowerCase(Locale.ROOT).replace('_', ' '),
                changedFields,
                beforeSnapshot,
                afterSnapshot,
                stepKey,
                cb.getShift() != null && cb.getShift().getShiftId() != null ? cb.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(cb.getOperation());
        client.emitEvent(orgId, new IngestEventItem(
                key,
                PROC_ASSET_LIFECYCLE,
                id,
                null,
                null,
                stepKey,
                "ADVANCE",
                cb.getStatus(),
                currentActorId(),
                handoffTo,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                opId != null ? PROC_OPERATION_LIFECYCLE : null,
                opId
        ));
    }

    private IngestEventItem buildCashBankCreatedItem(CashBank cb) {
        String id = cb.getCashBankId().toString();
        String parentId = cb.getParentCashBankId() != null ? cb.getParentCashBankId().toString() : null;
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "bankName", cb.getBankName());
        putIfNotNull(after, "startingAmount", cb.getStartingAmount());
        putIfNotNull(after, "status", cb.getStatus());
        if (cb.getOperation() != null) putIfNotNull(after, "operationId", cb.getOperation().getOperationId());
        if (cb.getShift() != null) putIfNotNull(after, "shiftId", cb.getShift().getShiftId());
        if (cb.getGate() != null) putIfNotNull(after, "gateId", cb.getGate().getGateId());
        if (parentId != null) after.put("parentCashBankId", parentId);

        Map<String, Object> payload = canonicalPayload(
                "CASH_BANK",
                id,
                parentId != null ? "CashBank split child created" : "CashBank created",
                new ArrayList<>(after.keySet()),
                Map.of(),
                after,
                parentId != null ? "SPLIT_CHILD_CREATED" : "ASSET_CREATED",
                cb.getShift() != null && cb.getShift().getShiftId() != null ? cb.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(cb.getOperation());
        String parentProcDef = parentId != null ? PROC_ASSET_LIFECYCLE : (opId != null ? PROC_OPERATION_LIFECYCLE : null);
        String parentExtId = parentId != null ? parentId : opId;

        return new IngestEventItem(
                initKey("cash_bank", id),
                PROC_ASSET_LIFECYCLE,
                id,
                null,
                null,
                "CREATED",
                "START",
                cb.getStatus() != null ? cb.getStatus() : "AVAILABLE",
                currentActorId(),
                cb.getPerson() != null && cb.getPerson().getPersonId() != null ? cb.getPerson().getPersonId().toString() : null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                parentProcDef,
                parentExtId
        );
    }

    // =========================================================================
    // TicketBook (ASSET_LIFECYCLE + ASSET_ACTION)
    // =========================================================================

    public void emitTicketBookCreated(TicketBook tb) {
        if (tb == null || tb.getTicketBookId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(tb.getOperation(), tb.getShift(), tb.getGate());
        client.emitEvent(orgId, buildTicketBookCreatedItem(tb));
    }

    public void emitTicketBooksCreatedBulk(List<TicketBook> ticketBooks) {
        if (ticketBooks == null || ticketBooks.isEmpty()) {
            return;
        }
        Map<UUID, List<IngestEventItem>> byOrg = new LinkedHashMap<>();
        for (TicketBook tb : ticketBooks) {
            if (tb == null || tb.getTicketBookId() == null) {
                continue;
            }
            UUID orgId = resolveOrgId(tb.getOperation(), tb.getShift(), tb.getGate());
            byOrg.computeIfAbsent(orgId, ignored -> new ArrayList<>()).add(buildTicketBookCreatedItem(tb));
        }
        byOrg.forEach(client::emitBulkEvents);
    }

    public void emitTicketBookSplitBulk(List<IngestEventItem> splitItems, UUID orgId) {
        if (splitItems == null || splitItems.isEmpty()) {
            return;
        }
        client.emitBulkEvents(orgId != null ? orgId : DEFAULT_ORG_ID, splitItems);
    }

    public IngestEventItem buildTicketBookSplitParentItem(TicketBook parent, Integer oldEndNum, TicketBook child, String eventId) {
        String parentId = parent.getTicketBookId().toString();
        Map<String, Object> before = new LinkedHashMap<>();
        putIfNotNull(before, "endNum", oldEndNum);
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "endNum", parent.getEndNum());
        putIfNotNull(after, "status", parent.getStatus());
        if (child != null && child.getTicketBookId() != null) {
            after.put("childTicketBookId", child.getTicketBookId().toString());
            putIfNotNull(after, "childStartNum", child.getStartNum());
            putIfNotNull(after, "childEndNum", child.getEndNum());
        }

        Map<String, Object> payload = canonicalPayload(
                "TICKET_BOOK",
                parentId,
                "TicketBook split with boundary adjustment",
                List.of("endNum", "status"),
                before,
                after,
                "SPLIT",
                parent.getShift() != null && parent.getShift().getShiftId() != null ? parent.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(parent.getOperation());
        return new IngestEventItem(
                hopKey("ticket_book", parentId, "SPLIT", eventId),
                PROC_ASSET_LIFECYCLE,
                parentId,
                null,
                null,
                "SPLIT",
                "ADVANCE",
                parent.getStatus(),
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                opId != null ? PROC_OPERATION_LIFECYCLE : null,
                opId
        );
    }

    public IngestEventItem buildTicketBookCreatedItem(TicketBook tb) {
        String id = tb.getTicketBookId().toString();
        String parentId = tb.getParentTicketBookId() != null ? tb.getParentTicketBookId().toString() : null;
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "scanCode", tb.getScanCode());
        putIfNotNull(after, "startNum", tb.getStartNum());
        putIfNotNull(after, "endNum", tb.getEndNum());
        putIfNotNull(after, "nextTicket", tb.getNextTicket());
        putIfNotNull(after, "status", tb.getStatus());
        if (tb.getOperation() != null) putIfNotNull(after, "operationId", tb.getOperation().getOperationId());
        if (tb.getShift() != null) putIfNotNull(after, "shiftId", tb.getShift().getShiftId());
        if (tb.getGate() != null) putIfNotNull(after, "gateId", tb.getGate().getGateId());
        if (parentId != null) after.put("parentTicketBookId", parentId);

        Map<String, Object> payload = canonicalPayload(
                "TICKET_BOOK",
                id,
                parentId != null ? "TicketBook split child created" : "TicketBook created",
                new ArrayList<>(after.keySet()),
                Map.of(),
                after,
                parentId != null ? "SPLIT_CHILD_CREATED" : "ASSET_CREATED",
                tb.getShift() != null && tb.getShift().getShiftId() != null ? tb.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(tb.getOperation());
        String parentProcDef = parentId != null ? PROC_ASSET_LIFECYCLE : (opId != null ? PROC_OPERATION_LIFECYCLE : null);
        String parentExtId = parentId != null ? parentId : opId;

        return new IngestEventItem(
                initKey("ticket_book", id),
                PROC_ASSET_LIFECYCLE,
                id,
                null,
                null,
                "CREATED",
                "START",
                tb.getStatus() != null ? tb.getStatus() : "AVAILABLE",
                currentActorId(),
                tb.getPerson() != null && tb.getPerson().getPersonId() != null ? tb.getPerson().getPersonId().toString() : null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                parentProcDef,
                parentExtId
        );
    }

    public void emitTicketBookUpdated(
            TicketBook tb,
            String beforeStatus,
            List<String> changedFields,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String eventId
    ) {
        if (tb == null || tb.getTicketBookId() == null) {
            return;
        }
        String stepKey = resolveAssetStepKey(beforeStatus, tb.getStatus(), tb.getPerson() != null, tb.getGate() != null, changedFields);
        emitTicketBookStep(tb, stepKey, changedFields, beforeSnapshot, afterSnapshot, eventId, false);
    }

    public void emitTicketBookCascadeEdited(
            TicketBook tb,
            List<String> changedFields,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String eventId
    ) {
        if (tb == null || tb.getTicketBookId() == null) {
            return;
        }
        emitTicketBookStep(tb, "EDITED", changedFields, beforeSnapshot, afterSnapshot, eventId, true);
    }

    private void emitTicketBookStep(
            TicketBook tb,
            String stepKey,
            List<String> changedFields,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String eventId,
            boolean isActionChild
    ) {
        UUID orgId = resolveOrgId(tb.getOperation(), tb.getShift(), tb.getGate());
        String id = tb.getTicketBookId().toString();
        String procCode = isActionChild ? PROC_ASSET_ACTION : PROC_ASSET_LIFECYCLE;
        String key = hopKey("ticket_book", id, isActionChild ? "CASCADE_" + stepKey : stepKey, eventId);
        String handoffTo = tb.getPerson() != null && tb.getPerson().getPersonId() != null
                ? tb.getPerson().getPersonId().toString()
                : (tb.getGate() != null && tb.getGate().getGateId() != null ? tb.getGate().getGateId().toString() : null);

        Map<String, Object> payload = canonicalPayload(
                "TICKET_BOOK",
                id,
                isActionChild ? "TicketBook split boundary cascade edit" : "TicketBook " + stepKey.toLowerCase(Locale.ROOT).replace('_', ' '),
                changedFields,
                beforeSnapshot,
                afterSnapshot,
                isActionChild ? "SPLIT_BOUNDARY_CASCADE" : stepKey,
                tb.getShift() != null && tb.getShift().getShiftId() != null ? tb.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(tb.getOperation());
        String parentProcDef = isActionChild ? PROC_ASSET_LIFECYCLE : (opId != null ? PROC_OPERATION_LIFECYCLE : null);
        String parentExtId = isActionChild ? id : opId;

        client.emitEvent(orgId, new IngestEventItem(
                key,
                procCode,
                isActionChild ? id + ":cascade:" + eventId : id,
                null,
                null,
                stepKey,
                isActionChild ? "START" : "ADVANCE",
                tb.getStatus(),
                currentActorId(),
                handoffTo,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                parentProcDef,
                parentExtId
        ));
    }

    // =========================================================================
    // CreditReport (CREDIT_REPORT_LIFECYCLE) — explicitly includes $0.00 slips
    // =========================================================================

    public void emitCreditReportSubmitted(CreditReport cr) {
        if (cr == null || cr.getCreditReportId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(cr.getOperation(), cr.getShift(), cr.getGate());
        String id = cr.getCreditReportId().toString();
        BigDecimal total = cr.getTotalAmount() != null ? cr.getTotalAmount() : BigDecimal.ZERO;
        boolean zeroBalance = total.compareTo(BigDecimal.ZERO) == 0;

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("totalAmount", total);
        after.put("zeroBalance", zeroBalance);
        putIfNotNull(after, "deviceId", cr.getDeviceId());
        if (cr.getOperation() != null) putIfNotNull(after, "operationId", cr.getOperation().getOperationId());
        if (cr.getShift() != null) putIfNotNull(after, "shiftId", cr.getShift().getShiftId());
        if (cr.getGate() != null) putIfNotNull(after, "gateId", cr.getGate().getGateId());

        Map<String, Object> payload = canonicalPayload(
                "CREDIT_REPORT",
                id,
                zeroBalance ? "Credit report submitted ($0.00 zero-balance slip)" : "Credit report submitted",
                new ArrayList<>(after.keySet()),
                Map.of(),
                after,
                zeroBalance ? "ZERO_BALANCE_SLIP_SUBMITTED" : "CREDIT_REPORT_SUBMITTED",
                cr.getShift() != null && cr.getShift().getShiftId() != null ? cr.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(cr.getOperation());
        client.emitEvent(orgId, new IngestEventItem(
                initKey("credit_report", id),
                PROC_CREDIT_REPORT_LIFECYCLE,
                id,
                null,
                null,
                "SUBMITTED",
                "START",
                "SUBMITTED",
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                opId != null ? PROC_OPERATION_LIFECYCLE : null,
                opId
        ));
    }

    public void emitCreditReportUpdated(
            CreditReport cr,
            List<String> changedFields,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String eventId
    ) {
        if (cr == null || cr.getCreditReportId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(cr.getOperation(), cr.getShift(), cr.getGate());
        String id = cr.getCreditReportId().toString();
        BigDecimal total = cr.getTotalAmount() != null ? cr.getTotalAmount() : BigDecimal.ZERO;
        boolean zeroBalance = total.compareTo(BigDecimal.ZERO) == 0;
        String stepKey = zeroBalance ? "VERIFIED" : "RECONCILED";

        Map<String, Object> after = new LinkedHashMap<>(afterSnapshot != null ? afterSnapshot : Map.of());
        after.put("totalAmount", total);
        after.put("zeroBalance", zeroBalance);

        Map<String, Object> payload = canonicalPayload(
                "CREDIT_REPORT",
                id,
                zeroBalance ? "Credit report updated ($0.00 zero-balance slip)" : "Credit report updated",
                changedFields,
                beforeSnapshot,
                after,
                zeroBalance ? "ZERO_BALANCE_SLIP_UPDATED" : "CREDIT_REPORT_UPDATED",
                cr.getShift() != null && cr.getShift().getShiftId() != null ? cr.getShift().getShiftId().toString() : null
        );

        String opId = operationIdOf(cr.getOperation());
        client.emitEvent(orgId, new IngestEventItem(
                hopKey("credit_report", id, stepKey, eventId),
                PROC_CREDIT_REPORT_LIFECYCLE,
                id,
                null,
                null,
                stepKey,
                "ADVANCE",
                stepKey,
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                opId != null ? PROC_OPERATION_LIFECYCLE : null,
                opId
        ));
    }

    // =========================================================================
    // Device (DEVICE_LIFECYCLE) — includes deviceId cascade edits
    // =========================================================================

    public void emitDeviceRegistered(Device device) {
        if (device == null || device.getId() == null) {
            return;
        }
        UUID orgId = device.getOrgId() != null ? device.getOrgId() : DEFAULT_ORG_ID;
        client.emitEvent(orgId, buildDeviceRegisteredItem(device));
    }

    public void emitDevicesRegisteredBulk(List<Device> devices) {
        if (devices == null || devices.isEmpty()) {
            return;
        }
        Map<UUID, List<IngestEventItem>> byOrg = new LinkedHashMap<>();
        for (Device d : devices) {
            if (d == null || d.getId() == null) {
                continue;
            }
            UUID orgId = d.getOrgId() != null ? d.getOrgId() : DEFAULT_ORG_ID;
            byOrg.computeIfAbsent(orgId, ignored -> new ArrayList<>()).add(buildDeviceRegisteredItem(d));
        }
        byOrg.forEach(client::emitBulkEvents);
    }

    private IngestEventItem buildDeviceRegisteredItem(Device device) {
        String id = device.getId().toString();
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "deviceId", device.getDeviceId());
        putIfNotNull(after, "deviceNumber", device.getDeviceNumber());
        putIfNotNull(after, "isActive", device.getIsActive());

        Map<String, Object> payload = canonicalPayload(
                "DEVICE",
                id,
                "Device registered in inventory",
                List.of("deviceId", "deviceNumber", "isActive"),
                Map.of(),
                after,
                "DEVICE_REGISTERED",
                null
        );

        return new IngestEventItem(
                initKey("device", id),
                PROC_DEVICE_LIFECYCLE,
                id,
                null,
                null,
                "REGISTERED",
                "START",
                Boolean.FALSE.equals(device.getIsActive()) ? "INACTIVE" : "ACTIVE",
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                null,
                null
        );
    }

    public void emitDeviceUpdated(
            Device device,
            boolean deviceIdChanged,
            String oldDeviceId,
            List<String> changedFields,
            String eventId
    ) {
        if (device == null || device.getId() == null) {
            return;
        }
        UUID orgId = device.getOrgId() != null ? device.getOrgId() : DEFAULT_ORG_ID;
        String id = device.getId().toString();
        String stepKey;
        if (deviceIdChanged) {
            stepKey = "DEVICE_ID_CASCADE_EDITED";
        } else if (Boolean.FALSE.equals(device.getIsActive())) {
            stepKey = "DECOMMISSIONED";
        } else {
            stepKey = "ASSIGNED_TO_GATE";
        }

        Map<String, Object> before = new LinkedHashMap<>();
        if (deviceIdChanged) {
            putIfNotNull(before, "deviceId", oldDeviceId);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "deviceId", device.getDeviceId());
        putIfNotNull(after, "deviceNumber", device.getDeviceNumber());
        putIfNotNull(after, "isActive", device.getIsActive());

        Map<String, Object> payload = canonicalPayload(
                "DEVICE",
                id,
                deviceIdChanged ? "Device ID cascade edit applied to linked assets" : "Device updated",
                changedFields,
                before,
                after,
                stepKey,
                null
        );

        client.emitEvent(orgId, new IngestEventItem(
                hopKey("device", id, stepKey, eventId),
                PROC_DEVICE_LIFECYCLE,
                id,
                null,
                null,
                stepKey,
                "DECOMMISSIONED".equals(stepKey) ? "COMPLETE" : "ADVANCE",
                Boolean.FALSE.equals(device.getIsActive()) ? "DECOMMISSIONED" : "ACTIVE",
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                null,
                null
        ));
    }

    public void emitDeviceDecommissioned(Device device, String eventId) {
        if (device == null || device.getId() == null) {
            return;
        }
        UUID orgId = device.getOrgId() != null ? device.getOrgId() : DEFAULT_ORG_ID;
        String id = device.getId().toString();

        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "deviceId", device.getDeviceId());
        after.put("isActive", false);

        Map<String, Object> payload = canonicalPayload(
                "DEVICE",
                id,
                "Device decommissioned",
                List.of("isActive"),
                Map.of("isActive", true),
                after,
                "DECOMMISSIONED",
                null
        );

        client.emitEvent(orgId, new IngestEventItem(
                hopKey("device", id, "DECOMMISSIONED", eventId),
                PROC_DEVICE_LIFECYCLE,
                id,
                null,
                null,
                "DECOMMISSIONED",
                "COMPLETE",
                "DECOMMISSIONED",
                currentActorId(),
                null,
                OffsetDateTime.now(ZoneOffset.UTC),
                payload,
                null,
                null
        ));
    }

    // =========================================================================
    // Audit-Only Events (no check-in heartbeats, drafts, or reads)
    // =========================================================================

    public void auditOperationConfigChanged(Operation op, String operationVerb, List<String> changedFields) {
        if (op == null || op.getOperationId() == null) {
            return;
        }
        UUID orgId = op.getOrgId() != null ? op.getOrgId() : DEFAULT_ORG_ID;
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("operationId", op.getOperationId().toString());
        after.put("verb", operationVerb);
        putIfNotNull(after, "isActive", op.getIsActive());
        putIfNotNull(after, "changedFields", changedFields);
        emitAudit(orgId, "OPERATION_CONFIG_CHANGED", "ASSET_OPERATIONS", op.getOperationId().toString(), operationVerb, after);
    }

    public void auditShiftConfigChanged(Shift shift, String operationVerb, List<String> changedFields) {
        if (shift == null || shift.getShiftId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(shift.getOperation(), shift, null);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("shiftId", shift.getShiftId().toString());
        if (shift.getOperation() != null) putIfNotNull(after, "operationId", shift.getOperation().getOperationId());
        putIfNotNull(after, "status", shift.getStatus());
        putIfNotNull(after, "traffic", shift.getTraffic());
        after.put("verb", operationVerb);
        putIfNotNull(after, "changedFields", changedFields);
        emitAudit(orgId, "SHIFT_CONFIG_CHANGED", "ASSET_OPERATIONS", shift.getShiftId().toString(), operationVerb, after);
    }

    public void auditGateConfigChanged(Gate gate, String operationVerb, List<String> changedFields) {
        if (gate == null || gate.getGateId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(gate.getOperation(), null, gate);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("gateId", gate.getGateId().toString());
        if (gate.getOperation() != null) putIfNotNull(after, "operationId", gate.getOperation().getOperationId());
        putIfNotNull(after, "isActive", gate.getIsActive());
        after.put("verb", operationVerb);
        putIfNotNull(after, "changedFields", changedFields);
        emitAudit(orgId, "GATE_CONFIG_CHANGED", "ASSET_OPERATIONS", gate.getGateId().toString(), operationVerb, after);
    }

    public void auditCaptainAssigned(GateCaptain captain, String operationVerb) {
        if (captain == null || captain.getGateCaptainId() == null) {
            return;
        }
        UUID orgId = resolveOrgId(captain.getOperation(), captain.getShift(), captain.getGate());
        // Zero PII: omit captainName; record only opaque UUIDs
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("gateCaptainId", captain.getGateCaptainId().toString());
        if (captain.getGate() != null && captain.getGate().getGateId() != null) {
            after.put("gateId", captain.getGate().getGateId().toString());
        }
        if (captain.getShift() != null && captain.getShift().getShiftId() != null) {
            after.put("shiftId", captain.getShift().getShiftId().toString());
        }
        if (captain.getOperation() != null && captain.getOperation().getOperationId() != null) {
            after.put("operationId", captain.getOperation().getOperationId().toString());
        }
        after.put("verb", operationVerb);
        emitAudit(orgId, "CAPTAIN_ASSIGNED", "ASSET_OPERATIONS", captain.getGateCaptainId().toString(), operationVerb, after);
    }

    public void auditBulkPersonUpload(UUID orgId, UUID shiftId, int count) {
        String entityId = shiftId != null ? shiftId.toString() : "bulk";
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("uploadedCount", count);
        putIfNotNull(after, "shiftId", shiftId != null ? shiftId.toString() : null);
        emitAudit(orgId != null ? orgId : DEFAULT_ORG_ID, "BULK_PERSON_UPLOAD_COMPLETED", "PERSON_BATCH", entityId, "BULK_UPLOAD", after);
    }

    public void auditBulkStickerUpload(UUID orgId, UUID shiftId, int count) {
        String entityId = shiftId != null ? shiftId.toString() : "bulk";
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("stickerCount", count);
        putIfNotNull(after, "shiftId", shiftId != null ? shiftId.toString() : null);
        emitAudit(orgId != null ? orgId : DEFAULT_ORG_ID, "BULK_STICKER_UPLOAD_COMPLETED", "PERSON_BATCH", entityId, "BULK_STICKER_UPLOAD", after);
    }

    public void auditSmartGateAllocation(UUID orgId, UUID shiftId, int assignedCount, int totalCount) {
        String entityId = shiftId != null ? shiftId.toString() : "allocation";
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("assignedCount", assignedCount);
        after.put("totalWorkers", totalCount);
        putIfNotNull(after, "shiftId", shiftId != null ? shiftId.toString() : null);
        emitAudit(orgId != null ? orgId : DEFAULT_ORG_ID, "SMART_GATE_ALLOCATION_COMPLETED", "GATE_ALLOCATION_BATCH", entityId, "SMART_ALLOCATION", after);
    }

    public void auditSalesTrackerUploaded(UUID orgId, UUID shiftId, UUID recordId, BigDecimal totalSales) {
        String entityId = shiftId != null ? shiftId.toString() : (recordId != null ? recordId.toString() : "sales");
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "shiftId", shiftId != null ? shiftId.toString() : null);
        putIfNotNull(after, "shiftSalesId", recordId != null ? recordId.toString() : null);
        putIfNotNull(after, "totalSales", totalSales);
        emitAudit(orgId != null ? orgId : DEFAULT_ORG_ID, "SALES_TRACKER_UPLOADED", "SALES_TRACKER", entityId, "SALES_UPLOAD", after);
    }

    public void auditSalesTrackerReset(UUID orgId, UUID shiftId) {
        String entityId = shiftId != null ? shiftId.toString() : "sales";
        Map<String, Object> after = new LinkedHashMap<>();
        putIfNotNull(after, "shiftId", shiftId != null ? shiftId.toString() : null);
        after.put("reset", true);
        emitAudit(orgId != null ? orgId : DEFAULT_ORG_ID, "SALES_TRACKER_RESET", "SALES_TRACKER", entityId, "SALES_RESET", after);
    }

    private void emitAudit(UUID orgId, String action, String entityType, String entityId, String reasonCode, Map<String, Object> after) {
        String actorId = currentActorId();
        String eventUuid = UUID.randomUUID().toString();
        String key = "assets:audit:" + entityType.toLowerCase(Locale.ROOT) + ":" + entityId + ":" + action + ":" + eventUuid;
        Map<String, Object> envelope = canonicalPayload(entityType, entityId, action, new ArrayList<>(after.keySet()), Map.of(), after, reasonCode, null);

        client.emitAudit(orgId, new AuditIngestRequest(
                key,
                action,
                entityType,
                entityId,
                actorId,
                "USER",
                List.of(),
                null,
                null,
                null,
                null,
                eventUuid,
                null,
                reasonCode,
                null,
                "SUCCESS",
                null,
                envelope
        ));
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    static String resolveAssetStepKey(String beforeStatus, String afterStatus, boolean hasPerson, boolean hasGate, List<String> changedFields) {
        String after = afterStatus != null ? afterStatus.trim().toUpperCase(Locale.ROOT) : "";
        String before = beforeStatus != null ? beforeStatus.trim().toUpperCase(Locale.ROOT) : "";

        if (after.contains("DAMAGED") || after.contains("VOID") || after.contains("DECOMMISSION")) {
            return "DAMAGED";
        }
        if (after.contains("RECONCILED") || after.contains("COMPLETED") || after.contains("COUNTED")) {
            return "RECONCILED";
        }
        if (after.contains("UNUSED")) {
            return "RETURNED_UNUSED";
        }
        if (after.contains("RETURNED")) {
            return "RETURNED";
        }
        if (after.contains("UNASSIGNED") || ("ASSIGNED".equals(before) && "AVAILABLE".equals(after))) {
            return "UNASSIGNED";
        }
        if (after.contains("ASSIGNED") || (changedFields != null && changedFields.contains("personStickerId") && hasPerson)) {
            return hasPerson ? "ASSIGNED_TO_SELLER" : "DEPLOYED_TO_GATE";
        }
        if (changedFields != null && changedFields.contains("gateId") && hasGate) {
            return "DEPLOYED_TO_GATE";
        }
        return "EDITED";
    }

    static String initKey(String entityType, String entityId) {
        return "assets:" + entityType + ":" + entityId + ":INIT";
    }

    static String hopKey(String entityType, String entityId, String stepKey, String eventId) {
        String suffix = (eventId != null && !eventId.isBlank()) ? eventId : UUID.randomUUID().toString();
        return "assets:" + entityType + ":" + entityId + ":" + stepKey + ":" + suffix;
    }

    private Map<String, Object> canonicalPayload(
            String entityType,
            String entityId,
            String summary,
            List<String> changedFields,
            Map<String, Object> before,
            Map<String, Object> after,
            String reasonCode,
            String referenceId
    ) {
        Map<String, Object> who = new LinkedHashMap<>();
        who.put("actorId", currentActorId());
        who.put("actorType", "USER");

        Map<String, Object> what = new LinkedHashMap<>();
        what.put("sourceService", SOURCE_SERVICE);
        what.put("entityType", entityType);
        what.put("entityId", entityId);
        what.put("summary", summary);

        Map<String, Object> when = new LinkedHashMap<>();
        when.put("occurredAt", OffsetDateTime.now(ZoneOffset.UTC).toString());

        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("changedFields", changedFields != null ? changedFields : List.of());
        delta.put("before", before != null ? before : Map.of());
        delta.put("after", after != null ? after : Map.of());

        Map<String, Object> why = new LinkedHashMap<>();
        why.put("reasonCode", reasonCode);
        if (referenceId != null) {
            why.put("referenceId", referenceId);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("who", who);
        root.put("what", what);
        root.put("when", when);
        root.put("delta", delta);
        root.put("why", why);
        return root;
    }

    private static String operationIdOf(Operation op) {
        return (op != null && op.getOperationId() != null) ? op.getOperationId().toString() : null;
    }

    private static UUID resolveOrgId(Operation op, Shift shift, Gate gate) {
        UUID resolved = AssetTenantUtil.resolveOrgId(op, shift, gate);
        return resolved != null ? resolved : DEFAULT_ORG_ID;
    }

    private static String currentActorId() {
        try {
            String username = AssetTenantUtil.resolveCurrentUsername();
            return (username != null && !username.isBlank()) ? username : "system";
        } catch (Exception ignored) {
            return "system";
        }
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }
}
