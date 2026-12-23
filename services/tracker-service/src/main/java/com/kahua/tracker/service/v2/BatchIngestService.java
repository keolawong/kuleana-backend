package com.kahua.tracker.service.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.ProcessTransitionRequest;
import com.kahua.tracker.util.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * V2 batch ingestion service backed directly by {@link ProcessTransitionService}
 * (legacy {@code tracker.tracking_landing_zone} was removed in V28).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BatchIngestService {

    private final ProcessTransitionService processTransitionService;

    @Transactional
    public IngestAcceptedResponse ingestBatch(UUID orgId, String actorId, List<IngestEventItem> events) {
        UUID batchId = UuidV7.generate();
        int processed = 0;

        for (IngestEventItem item : events) {
            try {
                var spawned = processTransitionService.spawnProcess(
                        orgId,
                        item.processDefCode(),
                        item.parentProcessId(),
                        item.parentHopId(),
                        item.externalId(),
                        item.idempotencyKey(),
                        item.ownerId() != null ? item.ownerId() : actorId,
                        item.payload(),
                        actorId,
                        List.of("SERVICE")
                );

                if (item.action() != null
                        && !"CREATE".equalsIgnoreCase(item.action())
                        && !"START".equalsIgnoreCase(item.action())) {
                    processTransitionService.transition(
                            orgId,
                            spawned.id(),
                            actorId,
                            List.of("SERVICE"),
                            new ProcessTransitionRequest(
                                    item.action(),
                                    item.stepKey(),
                                    item.handoffTo(),
                                    "INGEST_EVENT",
                                    null,
                                    item.idempotencyKey(),
                                    item.payload()
                            )
                    );
                }
                processed++;
            } catch (Exception e) {
                log.error("Batch {} event {} failed during v2 ingestion: {}",
                        batchId, item.idempotencyKey(), e.getMessage(), e);
            }
        }

        return new IngestAcceptedResponse(batchId, processed, "ACCEPTED");
    }

    /**
     * Retained for internal batch task webhook compatibility.
     */
    public int processBatch(UUID batchId, String workerId) {
        log.info("processBatch invoked for batch {} by worker {} (v2 ingestion is processed directly)", batchId, workerId);
        return 0;
    }
}
