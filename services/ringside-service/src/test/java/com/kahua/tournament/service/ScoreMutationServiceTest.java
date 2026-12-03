package com.kahua.tournament.service;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class ScoreMutationServiceTest {

    @Autowired private ScoreMutationService scoreMutationService;
    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private EventConfigRepository eventConfigRepository;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void idempotentBatchAndOptimisticLockingWorkCorrectly() {
        UUID orgId = UUID.randomUUID();
        Tournament t = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name("Spring Open")
            .settingsJson(objectMapper.createObjectNode())
            .build());
        EventConfig cfg = eventConfigRepository.save(EventConfig.builder()
            .orgId(orgId)
            .code("SPARRING")
            .name("Point Sparring")
            .scoringEngineType("SINGLE_ELIMINATION")
            .scoreboardTemplate("SPARRING_MATCH")
            .rulesJson(objectMapper.createObjectNode())
            .build());
        DivisionRun div = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId)
            .tournamentId(t.getId())
            .eventConfigId(cfg.getId())
            .name("Men 18+ Black Belt")
            .build());
        MatchOrHeat match = matchOrHeatRepository.save(MatchOrHeat.builder()
            .orgId(orgId)
            .divisionRunId(div.getId())
            .participantsJson(objectMapper.valueToTree(Map.of("red", Map.of("score", 0), "blue", Map.of("score", 0))))
            .clockStateJson(objectMapper.createObjectNode())
            .build());

        UUID key1 = UUID.randomUUID();
        var cmd1 = new ScoreEventCommand(
            key1, null, match.getId(), "SCORE_AWARDED",
            objectMapper.valueToTree(Map.of("side", "red", "delta", 2)),
            null, 0L
        );

        BatchScoreEventResponse res1 = scoreMutationService.processBatch(orgId, t.getId(), null, new BatchScoreEventRequest(List.of(cmd1)));
        assertThat(res1.results()).hasSize(1);
        assertThat(res1.results().getFirst().deduplicated()).isFalse();
        assertThat(res1.results().getFirst().newStateVersion()).isEqualTo(1L);

        // Retry with same idempotencyKey -> deduplicated
        BatchScoreEventResponse resRetry = scoreMutationService.processBatch(orgId, t.getId(), null, new BatchScoreEventRequest(List.of(cmd1)));
        assertThat(resRetry.results().getFirst().deduplicated()).isTrue();
        assertThat(resRetry.results().getFirst().seqNo()).isEqualTo(res1.results().getFirst().seqNo());

        // Stale state version -> StateConflictException
        var staleCmd = new ScoreEventCommand(
            UUID.randomUUID(), null, match.getId(), "SCORE_AWARDED",
            objectMapper.valueToTree(Map.of("side", "blue", "delta", 1)),
            null, 0L
        );
        assertThatThrownBy(() -> scoreMutationService.processBatch(orgId, t.getId(), null, new BatchScoreEventRequest(List.of(staleCmd))))
            .isInstanceOf(ScoreMutationService.StateConflictException.class);
    }
}
