package com.kahua.registration.service;

import com.kahua.registration.entity.OutboxStatus;
import com.kahua.registration.entity.RegistrationOutbox;
import com.kahua.registration.repository.RegistrationOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RegistrationOutboxServiceTest {

    @Mock
    private RegistrationOutboxRepository outboxRepository;

    @Mock
    private RegistrationOutboxStateService outboxStateService;

    @Mock
    private AssetsPersonSyncAdapter assetsPersonSyncAdapter;

    @Mock
    private RingsideTournamentSyncAdapter ringsideTournamentSyncAdapter;

    private RegistrationOutboxService service;

    @BeforeEach
    void setUp() {
        service = new RegistrationOutboxService(
                outboxRepository,
                outboxStateService,
                assetsPersonSyncAdapter,
                ringsideTournamentSyncAdapter
        );
    }

    @Test
    void marksSyncedOnSuccess() {
        UUID outboxId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        RegistrationOutbox outbox = RegistrationOutbox.builder()
                .id(outboxId)
                .submissionId(subId)
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .build();

        when(outboxRepository.findById(outboxId)).thenReturn(Optional.of(outbox));

        boolean result = service.processOutboxRecord(outboxId, 0);
        assertTrue(result);
        verify(assetsPersonSyncAdapter).syncSubmission(outbox);
        verify(ringsideTournamentSyncAdapter).syncSubmission(outbox);
        verify(outboxStateService).markSynced(outboxId);
    }

    @Test
    void throwsForTransientRetryAndMarksFailedOnFinalAttempt() {
        UUID outboxId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        RegistrationOutbox outbox = RegistrationOutbox.builder()
                .id(outboxId)
                .submissionId(subId)
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .build();

        when(outboxRepository.findById(outboxId)).thenReturn(Optional.of(outbox));
        doThrow(new RuntimeException("assets-service 503")).when(assetsPersonSyncAdapter).syncSubmission(any());

        // Attempt 1 -> throws so Cloud Tasks retries
        assertThrows(IllegalStateException.class, () -> service.processOutboxRecord(outboxId, 0));
        verify(outboxStateService).recordRetry(outboxId, 1);

        // Attempt 5 (retryCountHeader = 4) -> marks FAILED and returns false (HTTP 200 to stop retrying)
        boolean result = service.processOutboxRecord(outboxId, 4);
        assertFalse(result);
        verify(outboxStateService).markFailed(outboxId, 5);
    }
}
