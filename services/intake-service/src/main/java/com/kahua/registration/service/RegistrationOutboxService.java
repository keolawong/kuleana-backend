package com.kahua.registration.service;

import com.kahua.registration.entity.OutboxStatus;
import com.kahua.registration.entity.RegistrationOutbox;
import com.kahua.registration.repository.RegistrationOutboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class RegistrationOutboxService {

    private static final int MAX_ATTEMPTS = 5;

    private final RegistrationOutboxRepository outboxRepository;
    private final RegistrationOutboxStateService outboxStateService;
    private final AssetsPersonSyncAdapter assetsPersonSyncAdapter;
    private final RingsideTournamentSyncAdapter ringsideTournamentSyncAdapter;

    @Autowired(required = false)
    private TrackerEventClient trackerEventClient;

    public void setTrackerEventClient(TrackerEventClient trackerEventClient) {
        this.trackerEventClient = trackerEventClient;
    }

    public boolean processOutboxRecord(UUID outboxId, int retryCountHeader) {
        RegistrationOutbox outbox = outboxRepository.findById(outboxId)
                .orElseThrow(() -> new IllegalArgumentException("Outbox record not found: " + outboxId));

        if (outbox.getStatus() == OutboxStatus.SYNCED) {
            return true;
        }

        try {
            assetsPersonSyncAdapter.syncSubmission(outbox);
            ringsideTournamentSyncAdapter.syncSubmission(outbox);
            outboxStateService.markSynced(outboxId);
            emitSyncMilestone(outbox, "SYNCED_TO_ASSETS", "ADVANCE", "SYNCED", null);
            emitSyncMilestone(outbox, "SYNCED_TO_RINGSIDE", "ADVANCE", "SYNCED", null);
            return true;
        } catch (Exception ex) {
            int attempt = Math.max(outbox.getRetryCount() + 1, retryCountHeader + 1);
            if (attempt >= MAX_ATTEMPTS) {
                log.error("Outbox {} reached max attempts ({}); marking FAILED: {}", outboxId, attempt, ex.getMessage());
                outboxStateService.markFailed(outboxId, attempt);
                emitSyncMilestone(outbox, "SYNC_FAILED", "FAIL", "FAILED", "MAX_RETRIES_EXHAUSTED");
                return false;
            }
            log.warn("Outbox {} failed attempt {}/{}; scheduling retry: {}", outboxId, attempt, MAX_ATTEMPTS, ex.getMessage());
            outboxStateService.recordRetry(outboxId, attempt);
            throw new IllegalStateException("Outbox processing failed on attempt " + attempt, ex);
        }
    }

    private void emitSyncMilestone(
            RegistrationOutbox outbox,
            String stepKey,
            String action,
            String status,
            String reasonCode) {
        if (trackerEventClient == null || outbox.getOrgId() == null || outbox.getSubmissionId() == null) {
            return;
        }
        try {
            OffsetDateTime now = OffsetDateTime.now();
            String idempotencyKey = TrackerEventClient.registrationHopIdempotencyKey(
                    outbox.getSubmissionId(),
                    stepKey,
                    outbox.getId() != null ? outbox.getId().toString() : null);
            var payload = trackerEventClient.buildCanonicalPayload(
                    "intake-service",
                    "SERVICE",
                    List.of("SYSTEM"),
                    "REGISTRATION_SUBMISSION",
                    outbox.getSubmissionId().toString(),
                    "Registration " + stepKey.toLowerCase().replace('_', ' '),
                    now,
                    List.of("syncStatus"),
                    null,
                    null,
                    reasonCode != null ? reasonCode : stepKey,
                    outbox.getId() != null ? outbox.getId().toString() : null,
                    outbox.getEventType(),
                    Map.of("outboxEventType", outbox.getEventType() != null ? outbox.getEventType() : "SYNC"));
            String formId = null;
            if (outbox.getPayloadJson() != null && outbox.getPayloadJson().hasNonNull("formId")) {
                String candidate = outbox.getPayloadJson().get("formId").asText();
                if (candidate != null && !candidate.isBlank()) {
                    formId = candidate;
                }
            }
            trackerEventClient.emitProcessHop(
                    outbox.getOrgId(),
                    idempotencyKey,
                    TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE,
                    outbox.getSubmissionId().toString(),
                    formId != null ? TrackerEventClient.PROCESS_FORM_LIFECYCLE : null,
                    formId,
                    stepKey,
                    action,
                    status,
                    "intake-service",
                    null,
                    now,
                    payload);
        } catch (Exception ex) {
            log.warn("Failed to emit tracker sync milestone {} for outbox {}: {}", stepKey, outbox.getId(), ex.getMessage());
        }
    }
}
