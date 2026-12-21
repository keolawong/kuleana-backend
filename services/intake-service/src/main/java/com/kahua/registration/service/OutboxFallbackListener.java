package com.kahua.registration.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxFallbackListener {

    private final CloudTasksService cloudTasksService;
    private final RegistrationOutboxService outboxService;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutboxEnqueued(OutboxEnqueuedEvent event) {
        if (cloudTasksService.isTasksEnabled()) {
            return;
        }
        try {
            outboxService.processOutboxRecord(event.outboxId(), 0);
        } catch (Exception ex) {
            log.warn("Local async outbox fallback failed for {}: {}", event.outboxId(), ex.getMessage());
        }
    }
}
