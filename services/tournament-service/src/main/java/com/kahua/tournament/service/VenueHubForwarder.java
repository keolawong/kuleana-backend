package com.kahua.tournament.service;

import com.kahua.tournament.dto.ScoreDtos.BatchScoreEventRequest;
import com.kahua.tournament.dto.ScoreDtos.ScoreEventCommand;
import com.kahua.tournament.entity.ScoreEvent;
import com.kahua.tournament.repository.ScoreEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class VenueHubForwarder {

    private final ScoreEventRepository scoreEventRepository;

    @Value("${tournament.mode:CLOUD}")
    private String mode;

    @Value("${tournament.cloud-upstream-url:}")
    private String cloudUpstreamUrl;

    @Value("${security.internal-task-api-key:}")
    private String internalApiKey;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onScoreEventPersisted(ScoreMutationService.ScoreEventPersistedEvent persisted) {
        if (!isVenueHubEnabled()) return;
        forwardBatch(List.of(persisted.event()));
    }

    @Scheduled(fixedDelayString = "${tournament.hub-sync-interval-ms:2000}")
    public void drainPendingEvents() {
        if (!isVenueHubEnabled()) return;
        List<ScoreEvent> pending = scoreEventRepository.findTop100ByCloudSyncedAtUtcIsNullOrderBySeqNoAsc();
        if (!pending.isEmpty()) {
            forwardBatch(pending);
        }
    }

    private boolean isVenueHubEnabled() {
        return "VENUE_HUB".equalsIgnoreCase(mode) && cloudUpstreamUrl != null && !cloudUpstreamUrl.isBlank();
    }

    private void forwardBatch(List<ScoreEvent> events) {
        Map<UUID, List<ScoreEvent>> byTournament = events.stream()
            .collect(Collectors.groupingBy(ScoreEvent::getTournamentId));

        RestClient client = RestClient.builder().baseUrl(cloudUpstreamUrl).build();
        byTournament.forEach((tournamentId, list) -> {
            try {
                List<ScoreEventCommand> commands = list.stream()
                    .map(e -> new ScoreEventCommand(
                        e.getIdempotencyKey(),
                        e.getRingId(),
                        e.getMatchId(),
                        e.getEventType(),
                        e.getPayloadJson(),
                        e.getReasonCode(),
                        null
                    ))
                    .toList();

                client.post()
                    .uri("/api/internal/tournaments/{id}/events/batch", tournamentId)
                    .header("X-Internal-Api-Key", internalApiKey)
                    .header("X-Org-Id", list.getFirst().getOrgId().toString())
                    .body(new BatchScoreEventRequest(commands))
                    .retrieve()
                    .toBodilessEntity();

                Instant now = Instant.now();
                list.forEach(e -> e.setCloudSyncedAtUtc(now));
                scoreEventRepository.saveAll(list);
            } catch (Exception ex) {
                log.debug("VenueHub pass-through deferred (offline or unreachable): {}", ex.getMessage());
            }
        });
    }
}
