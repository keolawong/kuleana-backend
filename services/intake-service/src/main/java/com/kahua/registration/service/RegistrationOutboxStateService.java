package com.kahua.registration.service;

import com.kahua.registration.entity.OutboxStatus;
import com.kahua.registration.entity.RegistrationOutbox;
import com.kahua.registration.entity.SyncStatus;
import com.kahua.registration.repository.RegistrationOutboxRepository;
import com.kahua.registration.repository.RegistrationSubmissionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RegistrationOutboxStateService {

    private final RegistrationOutboxRepository outboxRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final Clock clock;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSynced(UUID outboxId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        RegistrationOutbox outbox = outboxRepository.findById(outboxId).orElseThrow();
        outbox.setStatus(OutboxStatus.SYNCED);
        outbox.setProcessedAtUtc(now);
        outboxRepository.save(outbox);

        submissionRepository.findById(outbox.getSubmissionId()).ifPresent(sub -> {
            sub.setSyncStatus(SyncStatus.SYNCED);
            submissionRepository.save(sub);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRetry(UUID outboxId, int attempt) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        RegistrationOutbox outbox = outboxRepository.findById(outboxId).orElseThrow();
        outbox.setRetryCount(attempt);
        outbox.setStatus(OutboxStatus.PENDING);
        outbox.setNextAttemptAtUtc(now.plusSeconds((long) Math.pow(2, attempt) * 10L));
        outboxRepository.save(outbox);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(UUID outboxId, int attempt) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        RegistrationOutbox outbox = outboxRepository.findById(outboxId).orElseThrow();
        outbox.setRetryCount(attempt);
        outbox.setStatus(OutboxStatus.FAILED);
        outbox.setProcessedAtUtc(now);
        outboxRepository.save(outbox);

        submissionRepository.findById(outbox.getSubmissionId()).ifPresent(sub -> {
            sub.setSyncStatus(SyncStatus.FAILED);
            submissionRepository.save(sub);
        });
    }
}
