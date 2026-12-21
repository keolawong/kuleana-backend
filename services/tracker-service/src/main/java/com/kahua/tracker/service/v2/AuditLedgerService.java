package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditEventResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditExportRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditExportResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditVerifyResponse;
import com.kahua.tracker.dto.v2.CursorPageResponse;
import com.kahua.tracker.entity.v2.AuditCheckpoint;
import com.kahua.tracker.entity.v2.AuditEvent;
import com.kahua.tracker.repository.v2.AuditCheckpointRepository;
import com.kahua.tracker.repository.v2.AuditEventRepository;
import com.kahua.tracker.util.CanonicalJson;
import com.kahua.tracker.util.KeysetCursor;
import com.kahua.tracker.util.PiiRedactor;
import com.kahua.tracker.util.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
@Slf4j
public class AuditLedgerService {

    private final AuditEventRepository auditEventRepository;
    private final AuditCheckpointRepository auditCheckpointRepository;
    private final JdbcTemplate jdbcTemplate;
    private final JdbcTemplate auditSealerJdbcTemplate;

    public AuditLedgerService(
            AuditEventRepository auditEventRepository,
            AuditCheckpointRepository auditCheckpointRepository,
            JdbcTemplate jdbcTemplate,
            @Qualifier("auditSealerJdbcTemplate") JdbcTemplate auditSealerJdbcTemplate
    ) {
        this.auditEventRepository = auditEventRepository;
        this.auditCheckpointRepository = auditCheckpointRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.auditSealerJdbcTemplate = auditSealerJdbcTemplate;
    }

    /**
     * Records an append-only audit event with write-time PII/secret redaction.
     * Executed inside the caller's transaction so no state change occurs without an audit record.
     */
    @Transactional
    public AuditEvent recordEvent(
            UUID orgId,
            String actorId,
            String actorType,
            List<String> actorRoles,
            String action,
            String entityType,
            String entityId,
            UUID processId,
            UUID rootProcessId,
            UUID parentProcessId,
            UUID hopId,
            String correlationId,
            String requestId,
            String reasonCode,
            UUID controlId,
            String outcome,
            JsonNode before,
            JsonNode after
    ) {
        JsonNode redactedBefore = PiiRedactor.redact(before);
        JsonNode redactedAfter = PiiRedactor.redact(after);
        OffsetDateTime now = OffsetDateTime.now();
        UUID id = UuidV7.generate();

        AuditEvent event = AuditEvent.builder()
                .id(id)
                .orgId(orgId)
                .occurredAt(now)
                .actorId(actorId != null ? actorId : "system")
                .actorType(actorType != null ? actorType : "USER")
                .actorRoles(actorRoles != null ? actorRoles.toArray(new String[0]) : new String[0])
                .action(action)
                .entityType(entityType)
                .entityId(entityId)
                .processId(processId)
                .rootProcessId(rootProcessId)
                .parentProcessId(parentProcessId)
                .hopId(hopId)
                .correlationId(correlationId)
                .requestId(requestId)
                .reasonCode(reasonCode)
                .controlId(controlId)
                .outcome(outcome != null ? outcome : "ALLOWED")
                .beforeJsonb(redactedBefore)
                .afterJsonb(redactedAfter)
                .build();

        AuditEvent saved = auditEventRepository.save(event);

        // Enqueue lightweight outbox marker in same txn for async sealer / downstream consumers
        try {
            jdbcTemplate.update(
                    "INSERT INTO tracker.audit_outbox (id, org_id, event_type, payload_jsonb, status, created_at) " +
                            "VALUES (?, ?, ?, CAST(? AS jsonb), 'PENDING', ?)",
                    UuidV7.generate(), orgId, action,
                    CanonicalJson.serialize(Map.of("auditEventId", id.toString(), "entityType", entityType, "entityId", entityId)),
                    now
            );
        } catch (Exception e) {
            log.debug("audit_outbox insert skipped or deferred: {}", e.getMessage());
        }

        return saved;
    }

    /**
     * Produces the deterministic canonical JSON representation used to compute and verify hash chains.
     */
    public String canonicalizeEventForHash(AuditEvent e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", e.getId() != null ? e.getId().toString() : null);
        payload.put("orgId", e.getOrgId() != null ? e.getOrgId().toString() : null);
        payload.put("seq", e.getSeq());
        payload.put("occurredAt", e.getOccurredAt() != null ? e.getOccurredAt().toInstant().toString() : null);
        payload.put("actorId", e.getActorId());
        payload.put("actorType", e.getActorType());
        payload.put("action", e.getAction());
        payload.put("entityType", e.getEntityType());
        payload.put("entityId", e.getEntityId());
        payload.put("processId", e.getProcessId() != null ? e.getProcessId().toString() : null);
        payload.put("rootProcessId", e.getRootProcessId() != null ? e.getRootProcessId().toString() : null);
        payload.put("parentProcessId", e.getParentProcessId() != null ? e.getParentProcessId().toString() : null);
        payload.put("hopId", e.getHopId() != null ? e.getHopId().toString() : null);
        payload.put("reasonCode", e.getReasonCode());
        payload.put("controlId", e.getControlId() != null ? e.getControlId().toString() : null);
        payload.put("outcome", e.getOutcome());
        payload.put("before", e.getBeforeJsonb());
        payload.put("after", e.getAfterJsonb());
        return CanonicalJson.serialize(payload);
    }

    /**
     * Async single-sequencer batch sealer per org to avoid hot-row contention at high write rates.
     * Seals unsealed events with monotonic seq + SHA-256 hash chain and creates a Merkle checkpoint.
     */
    @Transactional
    public int sealPendingEventsForOrg(UUID orgId) {
        List<AuditEvent> unsealed = auditEventRepository.findUnsealedByOrg(orgId);
        if (unsealed.isEmpty()) {
            return 0;
        }

        Optional<AuditEvent> latestOpt = auditEventRepository.findLatestSealed(orgId);
        long nextSeq = latestOpt.map(e -> e.getSeq() + 1L).orElse(1L);
        byte[] prevHash = latestOpt.map(AuditEvent::getHash).orElse(new byte[32]);

        OffsetDateTime sealedAt = OffsetDateTime.now();
        long fromSeq = nextSeq;
        List<byte[]> leafHashes = new ArrayList<>(unsealed.size());

        for (AuditEvent event : unsealed) {
            event.setSeq(nextSeq);
            event.setPrevHash(prevHash);
            byte[] hash = CanonicalJson.chainHash(prevHash, canonicalizeEventForHash(event));
            event.setHash(hash);
            event.setSealedAt(sealedAt);
            // Update exclusively through the dedicated tracker_audit_sealer JdbcTemplate
            // so the runtime tracker_app role never holds UPDATE privileges on audit_event.
            auditSealerJdbcTemplate.update(
                    "UPDATE tracker.audit_event SET seq = ?, prev_hash = ?, hash = ?, sealed_at = ? WHERE id = ? AND occurred_at = ?",
                    nextSeq, prevHash, hash, sealedAt, event.getId(), event.getOccurredAt()
            );

            leafHashes.add(hash);
            prevHash = hash;
            nextSeq++;
        }

        long toSeq = nextSeq - 1L;
        byte[] merkleRoot = CanonicalJson.merkleRoot(leafHashes);

        AuditCheckpoint checkpoint = AuditCheckpoint.builder()
                .id(UuidV7.generate())
                .orgId(orgId)
                .fromSeq(fromSeq)
                .toSeq(toSeq)
                .eventCount(unsealed.size())
                .merkleRoot(merkleRoot)
                .createdAt(sealedAt)
                .build();
        auditCheckpointRepository.save(checkpoint);

        return unsealed.size();
    }

    /**
     * Verifies the tamper-evident SHA-256 hash chain for an org over [fromSeq, toSeq].
     * Detects sequence gaps, broken prev_hash links, and modified event payloads.
     */
    @Transactional(readOnly = true)
    public AuditVerifyResponse verifyChain(UUID orgId, Long fromSeq, Long toSeq) {
        long start = (fromSeq != null && fromSeq > 0) ? fromSeq : 1L;
        long end = (toSeq != null && toSeq >= start) ? toSeq : Long.MAX_VALUE;
        OffsetDateTime now = OffsetDateTime.now();

        List<AuditEvent> events = auditEventRepository.findSealedRange(orgId, start, end);
        if (events.isEmpty()) {
            return new AuditVerifyResponse(orgId, true, 0L, null, "No sealed events in range", null, now);
        }

        long expectedSeq = start;
        byte[] expectedPrevHash = (start == 1L) ? new byte[32] : events.get(0).getPrevHash();
        byte[] latestHash = null;
        long checked = 0L;

        for (AuditEvent event : events) {
            if (event.getSeq() == null || event.getSeq() != expectedSeq) {
                return new AuditVerifyResponse(orgId, false, checked, expectedSeq,
                        "Sequence gap detected: expected seq " + expectedSeq + " but found " + event.getSeq(),
                        CanonicalJson.toHex(latestHash), now);
            }

            if (checked > 0 || start == 1L) {
                if (!Arrays.equals(expectedPrevHash, event.getPrevHash())) {
                    return new AuditVerifyResponse(orgId, false, checked, event.getSeq(),
                            "prev_hash mismatch at seq " + event.getSeq(),
                            CanonicalJson.toHex(latestHash), now);
                }
            }

            byte[] recomputed = CanonicalJson.chainHash(event.getPrevHash(), canonicalizeEventForHash(event));
            if (!Arrays.equals(recomputed, event.getHash())) {
                return new AuditVerifyResponse(orgId, false, checked, event.getSeq(),
                        "Content hash mismatch (tamper detected) at seq " + event.getSeq(),
                        CanonicalJson.toHex(latestHash), now);
            }

            expectedPrevHash = event.getHash();
            latestHash = event.getHash();
            expectedSeq++;
            checked++;
        }

        return new AuditVerifyResponse(orgId, true, checked, null,
                "Hash chain intact across " + checked + " sealed events",
                CanonicalJson.toHex(latestHash), now);
    }

    @Transactional(readOnly = true)
    public CursorPageResponse<AuditEventResponse> searchEvents(
            UUID orgId, UUID processId, UUID rootProcessId, String actorId, String action,
            String cursor, int limit
    ) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        KeysetCursor decoded = KeysetCursor.decode(cursor);
        List<AuditEvent> rows = auditEventRepository.searchKeyset(
                orgId, processId, rootProcessId,
                emptyToNull(actorId), emptyToNull(action),
                decoded != null ? decoded.timestamp() : null,
                decoded != null ? decoded.id() : null,
                safeLimit + 1
        );

        boolean hasMore = rows.size() > safeLimit;
        List<AuditEvent> pageRows = hasMore ? rows.subList(0, safeLimit) : rows;
        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            AuditEvent last = pageRows.get(pageRows.size() - 1);
            nextCursor = KeysetCursor.encode(last.getOccurredAt(), last.getId());
        }

        List<AuditEventResponse> items = pageRows.stream().map(this::toResponse).toList();
        return CursorPageResponse.of(items, nextCursor, items.size());
    }

    /**
     * Generates a signed-manifest audit export and audits the export action itself.
     */
    @Transactional
    public AuditExportResponse exportEvents(
            UUID orgId, String actorId, List<String> actorRoles, AuditExportRequest request
    ) {
        long start = (request.fromSeq() != null && request.fromSeq() > 0) ? request.fromSeq() : 1L;
        long end = (request.toSeq() != null && request.toSeq() >= start) ? request.toSeq() : Long.MAX_VALUE;
        List<AuditEvent> events = auditEventRepository.findSealedRange(orgId, start, end).stream()
                .filter(e -> request.processId() == null || request.processId().equals(e.getProcessId()))
                .filter(e -> request.rootProcessId() == null || request.rootProcessId().equals(e.getRootProcessId()))
                .toList();

        boolean csv = "CSV".equalsIgnoreCase(request.format());
        StringBuilder sb = new StringBuilder();
        if (csv) {
            sb.append("seq,id,occurred_at,actor_id,action,entity_type,entity_id,process_id,outcome,hash\n");
            for (AuditEvent e : events) {
                sb.append(e.getSeq()).append(',')
                        .append(e.getId()).append(',')
                        .append(e.getOccurredAt()).append(',')
                        .append(csvEscape(e.getActorId())).append(',')
                        .append(csvEscape(e.getAction())).append(',')
                        .append(csvEscape(e.getEntityType())).append(',')
                        .append(csvEscape(e.getEntityId())).append(',')
                        .append(e.getProcessId() != null ? e.getProcessId() : "").append(',')
                        .append(csvEscape(e.getOutcome())).append(',')
                        .append(CanonicalJson.toHex(e.getHash()))
                        .append('\n');
            }
        } else {
            for (AuditEvent e : events) {
                sb.append(canonicalizeEventForHash(e)).append('\n');
            }
        }

        String content = sb.toString();
        String manifestSha256 = CanonicalJson.sha256Hex(content);
        UUID exportId = UuidV7.generate();
        Long actualFrom = events.isEmpty() ? null : events.get(0).getSeq();
        Long actualTo = events.isEmpty() ? null : events.get(events.size() - 1).getSeq();

        recordEvent(
                orgId, actorId, "USER", actorRoles,
                "AUDIT_EXPORT", "audit_export", exportId.toString(),
                request.processId(), request.rootProcessId(), null, null,
                null, exportId.toString(), "AUDIT_EXPORT", null, "ALLOWED",
                null, null
        );

        return new AuditExportResponse(
                exportId, orgId, "READY", events.size(), actualFrom, actualTo,
                manifestSha256, actorId, OffsetDateTime.now(), content
        );
    }

    public AuditEventResponse toResponse(AuditEvent e) {
        return new AuditEventResponse(
                e.getId(), e.getOrgId(), e.getSeq(), e.getOccurredAt(),
                e.getActorId(), e.getActorType(),
                e.getActorRoles() != null ? Arrays.asList(e.getActorRoles()) : List.of(),
                e.getAction(), e.getEntityType(), e.getEntityId(),
                e.getProcessId(), e.getRootProcessId(), e.getParentProcessId(), e.getHopId(),
                e.getCorrelationId(), e.getRequestId(), e.getReasonCode(), e.getControlId(),
                e.getOutcome(), e.getBeforeJsonb(), e.getAfterJsonb(),
                CanonicalJson.toHex(e.getPrevHash()), CanonicalJson.toHex(e.getHash()),
                e.getSealedAt()
        );
    }

    private static String emptyToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String csvEscape(String value) {
        if (value == null) return "";
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
