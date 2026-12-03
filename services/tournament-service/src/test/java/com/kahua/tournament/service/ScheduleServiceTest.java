package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScheduleServiceTest {

    @Mock private TournamentRepository tournamentRepository;
    @Mock private RingRepository ringRepository;
    @Mock private DivisionRunRepository divisionRunRepository;
    @Mock private CompetitorEntryRepository competitorEntryRepository;
    @Mock private MatchOrHeatRepository matchOrHeatRepository;

    @InjectMocks
    private ScheduleService scheduleService;

    @Test
    void generateSchedule_calculatesDurationForByesAndMatches() {
        UUID orgId = UUID.randomUUID();
        UUID tournamentId = UUID.randomUUID();
        UUID ringId = UUID.randomUUID();
        UUID soloBracketId = UUID.randomUUID();
        UUID fullBracketId = UUID.randomUUID();

        Tournament t = Tournament.builder()
            .id(tournamentId).orgId(orgId).name("Open")
            .defaultMatchDurationInMinutes(5)
            .startsAtUtc(Instant.parse("2026-05-01T09:00:00Z"))
            .build();
        Ring ring = Ring.builder().id(ringId).orgId(orgId).tournamentId(tournamentId).name("Ring 1").isActive(true).build();
        DivisionRun solo = DivisionRun.builder().id(soloBracketId).orgId(orgId).tournamentId(tournamentId).ringId(ringId).name("Solo").isActive(true).build();
        DivisionRun full = DivisionRun.builder().id(fullBracketId).orgId(orgId).tournamentId(tournamentId).ringId(ringId).name("Full").isActive(true).build();

        when(tournamentRepository.findByIdAndOrgId(tournamentId, orgId)).thenReturn(Optional.of(t));
        when(ringRepository.findByTournamentIdOrderByDisplayOrderAsc(tournamentId)).thenReturn(List.of(ring));
        when(divisionRunRepository.findByRingIdOrderBySequenceOrderAsc(ringId)).thenReturn(List.of(solo, full));
        when(divisionRunRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        when(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(soloBracketId)).thenReturn(List.of(
            CompetitorEntry.builder().id(UUID.randomUUID()).personId(UUID.randomUUID()).displayName("A").publicDisplayName("A").build()
        ));
        when(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(fullBracketId)).thenReturn(List.of(
            CompetitorEntry.builder().id(UUID.randomUUID()).personId(UUID.randomUUID()).displayName("B").publicDisplayName("B").build(),
            CompetitorEntry.builder().id(UUID.randomUUID()).personId(UUID.randomUUID()).displayName("C").publicDisplayName("C").build()
        ));
        when(matchOrHeatRepository.findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(fullBracketId)).thenReturn(List.of(
            MatchOrHeat.builder().id(UUID.randomUUID()).competitor1PersonId(UUID.randomUUID()).competitor2PersonId(UUID.randomUUID()).build()
        ));

        List<Map<String, Object>> result = scheduleService.generateSchedule(orgId, tournamentId);
        assertEquals(1, result.size());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> slots = (List<Map<String, Object>>) result.get(0).get("slots");
        assertEquals(2, slots.size());
        assertEquals(3L, slots.get(0).get("estimatedDurationInMinutes")); // ceil(5 / 2.0)
        assertEquals(5L, slots.get(1).get("estimatedDurationInMinutes")); // 1 match * 5
    }
}
