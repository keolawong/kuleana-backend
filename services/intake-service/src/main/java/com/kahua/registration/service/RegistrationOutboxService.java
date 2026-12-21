package com.kahua.registration.service;

import com.kahua.registration.entity.OutboxStatus;
import com.kahua.registration.entity.RegistrationOutbox;
import com.kahua.registration.repository.RegistrationOutboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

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
            return true;
        } catch (Exception ex) {
            int attempt = Math.max(outbox.getRetryCount() + 1, retryCountHeader + 1);
            if (attempt >= MAX_ATTEMPTS) {
                log.error("Outbox {} reached max attempts ({}); marking FAILED: {}", outboxId, attempt, ex.getMessage());
                outboxStateService.markFailed(outboxId, attempt);
                return false;
            }
            log.warn("Outbox {} failed attempt {}/{}; scheduling retry: {}", outboxId, attempt, MAX_ATTEMPTS, ex.getMessage());
            outboxStateService.recordRetry(outboxId, attempt);
            throw new IllegalStateException("Outbox processing failed on attempt " + attempt, ex);
        }
    }
}
