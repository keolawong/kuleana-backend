package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.service.CloudTasksService;
import com.kahua.tracker.util.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * High-volume ingestion service using {@code JdbcTemplate.batchUpdate} (bypassing JPA per-row overhead),
 * single Cloud Task dispatch per batch, and {@code FOR UPDATE SKIP LOCKED} worker claim with dead-lettering.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BatchIngestService {

    private static final int MAX_RETRIES = 5;

    private final JdbcTemplate jdbcTemplate;
    private final CloudTasksService cloudTasksService;
    private final ProcessTransitionService processTransitionService;
    private final ObjectMapper objectMapper;

    @Transactional
    public IngestAcceptedResponse ingestBatch(UUID orgId, String actorId, List<IngestEventItem> events) {
        UUID batchId = UuidV7.generate();
        OffsetDateTime now = OffsetDateTime.now();

        List<Object[]> batchArgs = new ArrayList<>(events.size());
        for (IngestEventItem item : events) {
            try {
                Map<String, Object> envelope = new LinkedHashMap<>();
                envelope.put("orgId", orgId.toString());
                envelope.put("event", item);
                String json = objectMapper.writeValueAsString(envelope);
                batchArgs.add(new Object[]{
                        UuidV7.generate(),
                        orgId,
                        batchId,
                        item.idempotencyKey().trim(),
                        json,
                        actorId,
                        "LANDED",
                        0,
                        Timestamp.from(now.toInstant()),
                        Timestamp.from(now.toInstant())
                });
            } catch (Exception e) {
                throw new IllegalArgumentException("Failed to serialize ingest event: " + item.idempotencyKey(), e);
            }
        }

        jdbcTemplate.batchUpdate(
                """
                INSERT INTO tracker.tracking_landing_zone
                    (id, org_id, batch_id, idempotency_key, payload, original_user, status, retry_count, created_at, updated_at)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                batchArgs
        );

        // Single Cloud Task per batch (replaces 1-task-per-event storm)
        try {
            cloudTasksService.enqueueBatchTask(batchId);
        } catch (Exception e) {
            log.warn("Cloud Tasks enqueue deferred for batch {} (will be picked up by sweeper): {}", batchId, e.getMessage());
        }

        return new IngestAcceptedResponse(batchId, events.size(), "ACCEPTED");
    }

    /**
     * Worker entry point called by Cloud Tasks for a single batch.
     * Claims pending rows with {@code FOR UPDATE SKIP LOCKED}, isolates poison-pill failures,
     * and transitions exhausted records to {@code DEAD_LETTER} after {@value #MAX_RETRIES} retries.
     */
    @Transactional
    public int processBatch(UUID batchId, String workerId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT id, payload::text AS payload_text, original_user, retry_count
                FROM tracker.tracking_landing_zone
                WHERE batch_id = ? AND status IN ('LANDED', 'PROCESSING')
                ORDER BY created_at ASC
                FOR UPDATE SKIP LOCKED
                """,
                batchId
        );

        int processed = 0;
        for (Map<String, Object> row : rows) {
            UUID rowId = (UUID) row.get("id");
            int retries = row.get("retry_count") instanceof Number n ? n.intValue() : 0;
            String originalUser = (String) row.get("original_user");

            try {
                var root = objectMapper.readTree((String) row.get("payload_text"));
                UUID orgId = UUID.fromString(root.get("orgId").asText());
                IngestEventItem item = objectMapper.treeToValue(root.get("event"), IngestEventItem.class);

                var spawned = processTransitionService.spawnProcess(
                        orgId,
                        item.processDefCode(),
                        item.parentProcessId(),
                        item.parentHopId(),
                        item.externalId(),
                        item.idempotencyKey(),
                        item.ownerId() != null ? item.ownerId() : originalUser,
                        item.payload(),
                        originalUser,
                        List.of("SERVICE")
                );

                if (item.action() != null && !"CREATE".equalsIgnoreCase(item.action()) && !"START".equalsIgnoreCase(item.action())) {
                    processTransitionService.transition(
                            orgId,
                            spawned.id(),
                            originalUser,
                            List.of("SERVICE"),
                            new ProcessTransitionRequest(
                                    item.action(), item.stepKey(), item.handoffTo(),
                                    "INGEST_EVENT", null, item.idempotencyKey(), item.payload()
                            )
                    );
                }

                jdbcTemplate.update(
                        "UPDATE tracker.tracking_landing_zone SET status = 'COMPLETED', claimed_by = ?, error_message = NULL, updated_at = NOW() WHERE id = ?",
                        workerId, rowId
                );
                processed++;
            } catch (Exception e) {
                int nextRetry = retries + 1;
                String newStatus = nextRetry >= MAX_RETRIES ? "DEAD_LETTER" : "PROCESSING";
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                jdbcTemplate.update(
                        "UPDATE tracker.tracking_landing_zone SET status = ?, retry_count = ?, claimed_by = ?, error_message = ?, updated_at = NOW() WHERE id = ?",
                        newStatus, nextRetry, workerId, msg.length() > 1000 ? msg.substring(0, 1000) : msg, rowId
                );
                log.error("Batch {} event {} failed (attempt {} -> {})", batchId, rowId, nextRetry, newStatus, e);
            }
        }

        return processed;
    }
}
