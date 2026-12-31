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

    @Mock
    private TrackerEventClient trackerEventClient;

    private RegistrationOutboxService service;

    @BeforeEach
    void setUp() {
        service = new RegistrationOutboxService(
                outboxRepository,
                outboxStateService,
                assetsPersonSyncAdapter,
                ringsideTournamentSyncAdapter
        );
        service.setTrackerEventClient(trackerEventClient);
    }

    @Test
    void marksSyncedOnSuccess() {
        UUID orgId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        UUID formId = UUID.randomUUID();
        RegistrationOutbox outbox = RegistrationOutbox.builder()
                .id(outboxId)
                .orgId(orgId)
                .submissionId(subId)
                .eventType("SUBMISSION_CONFIRMED")
                .payloadJson(new tools.jackson.databind.ObjectMapper().createObjectNode().put("formId", formId.toString()))
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .build();

        when(outboxRepository.findById(outboxId)).thenReturn(Optional.of(outbox));

        boolean result = service.processOutboxRecord(outboxId, 0);
        assertTrue(result);
        verify(assetsPersonSyncAdapter).syncSubmission(outbox);
        verify(ringsideTournamentSyncAdapter).syncSubmission(outbox);
        verify(outboxStateService).markSynced(outboxId);
        verify(trackerEventClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE),
                eq(subId.toString()), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                eq("SYNCED_TO_ASSETS"), eq("ADVANCE"), eq("SYNCED"),
                any(), any(), any(), any());
        verify(trackerEventClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE),
                eq(subId.toString()), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                eq("SYNCED_TO_RINGSIDE"), eq("ADVANCE"), eq("SYNCED"),
                any(), any(), any(), any());
    }

    @Test
    void throwsForTransientRetryAndMarksFailedOnFinalAttempt() {
        UUID orgId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        RegistrationOutbox outbox = RegistrationOutbox.builder()
                .id(outboxId)
                .orgId(orgId)
                .submissionId(subId)
                .eventType("SUBMISSION_CONFIRMED")
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .build();

        when(outboxRepository.findById(outboxId)).thenReturn(Optional.of(outbox));
        doThrow(new RuntimeException("assets-service 503")).when(assetsPersonSyncAdapter).syncSubmission(any());

        // Attempt 1 -> throws so Cloud Tasks retries; NO tracker milestone hop emitted
        assertThrows(IllegalStateException.class, () -> service.processOutboxRecord(outboxId, 0));
        verify(outboxStateService).recordRetry(outboxId, 1);
        verify(trackerEventClient, never()).emitProcessHop(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        // Attempt 5 (retryCountHeader = 4) -> marks FAILED and emits single SYNC_FAILED milestone hop
        boolean result = service.processOutboxRecord(outboxId, 4);
        assertFalse(result);
        verify(outboxStateService).markFailed(outboxId, 5);
        verify(trackerEventClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE),
                eq(subId.toString()), isNull(), isNull(),
                eq("SYNC_FAILED"), eq("FAIL"), eq("FAILED"),
                any(), any(), any(), any());
    }
}
