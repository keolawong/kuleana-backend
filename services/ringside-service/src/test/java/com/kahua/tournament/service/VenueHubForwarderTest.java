package com.kahua.tournament.service;

import com.kahua.tournament.entity.ScoreEvent;
import com.kahua.tournament.repository.ScoreEventRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class VenueHubForwarderTest {

    @Mock
    private ScoreEventRepository scoreEventRepository;

    @InjectMocks
    private VenueHubForwarder forwarder;

    @Test
    void doesNotQueryPendingEventsWhenInCloudMode() {
        ReflectionTestUtils.setField(forwarder, "mode", "CLOUD");
        ReflectionTestUtils.setField(forwarder, "cloudUpstreamUrl", "https://cloud.example.com");

        forwarder.drainPendingEvents();

        verifyNoInteractions(scoreEventRepository);
    }

    @Test
    void leavesCloudSyncedNullWhenUpstreamIsUnreachable() {
        ReflectionTestUtils.setField(forwarder, "mode", "VENUE_HUB");
        ReflectionTestUtils.setField(forwarder, "cloudUpstreamUrl", "http://127.0.0.1:59999");
        ReflectionTestUtils.setField(forwarder, "internalApiKey", "key");

        ScoreEvent ev = ScoreEvent.builder()
            .id(UUID.randomUUID())
            .orgId(UUID.randomUUID())
            .tournamentId(UUID.randomUUID())
            .seqNo(1L)
            .eventType("SCORE_AWARDED")
            .payloadJson(new ObjectMapper().createObjectNode())
            .idempotencyKey(UUID.randomUUID())
            .build();

        when(scoreEventRepository.findTop100ByCloudSyncedAtUtcIsNullOrderBySeqNoAsc()).thenReturn(List.of(ev));

        forwarder.drainPendingEvents();

        verify(scoreEventRepository, never()).saveAll(any());
    }
}
