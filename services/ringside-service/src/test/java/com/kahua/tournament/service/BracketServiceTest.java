package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BracketServiceTest {

    @Mock private BracketResultRepository bracketResultRepository;
    @Mock private DivisionRunRepository divisionRunRepository;
    @Mock private CompetitorEntryRepository competitorEntryRepository;
    @Mock private TrackerEventClient trackerEventClient;

    @InjectMocks
    private BracketResultService bracketResultService;

    @Test
    void generateSeedArray_producesStandardPowerOfTwoPairings() {
        assertArrayEquals(new int[]{1, 4, 2, 3}, BracketService.generateSeedArray(4));
        assertArrayEquals(new int[]{1, 8, 4, 5, 2, 7, 3, 6}, BracketService.generateSeedArray(8));
    }

    @Test
    void getResultsForTournament_excludesExhibitionByDefault() {
        UUID orgId = UUID.randomUUID();
        UUID tournamentId = UUID.randomUUID();
        UUID officialId = UUID.randomUUID();
        UUID exhibitionId = UUID.randomUUID();

        DivisionRun official = DivisionRun.builder().id(officialId).orgId(orgId).tournamentId(tournamentId).name("Official").isExhibition(false).isActive(true).build();
        DivisionRun exhibition = DivisionRun.builder().id(exhibitionId).orgId(orgId).tournamentId(tournamentId).name("Exhib").isExhibition(true).isActive(true).build();

        when(divisionRunRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId))
            .thenReturn(List.of(official, exhibition));
        when(bracketResultRepository.findByDivisionRunIdInAndOrgIdOrderByPlacementAsc(List.of(officialId), orgId))
            .thenReturn(List.of(BracketResult.builder().id(UUID.randomUUID()).orgId(orgId).divisionRunId(officialId).personId(UUID.randomUUID()).placement(1).build()));

        List<BracketResult> defaultResults = bracketResultService.getResultsForTournament(orgId, tournamentId, false);
        assertEquals(1, defaultResults.size());
        verify(bracketResultRepository).findByDivisionRunIdInAndOrgIdOrderByPlacementAsc(List.of(officialId), orgId);
    }

    @Test
    void autoFinalizeUncontested_marksSingleCompetitorBracketCompleted() {
        UUID orgId = UUID.randomUUID();
        UUID tournamentId = UUID.randomUUID();
        UUID bracketId = UUID.randomUUID();
        UUID personId = UUID.randomUUID();

        DivisionRun solo = DivisionRun.builder().id(bracketId).orgId(orgId).tournamentId(tournamentId).name("Solo").status("QUEUED").isActive(true).build();
        CompetitorEntry entry = CompetitorEntry.builder().id(UUID.randomUUID()).orgId(orgId).divisionRunId(bracketId).personId(personId).displayName("Solo Athlete").publicDisplayName("Solo Athlete").build();

        when(divisionRunRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId))
            .thenReturn(List.of(solo));
        when(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(bracketId)).thenReturn(List.of(entry));
        when(divisionRunRepository.findByIdAndOrgId(bracketId, orgId)).thenReturn(Optional.of(solo));
        when(bracketResultRepository.findByDivisionRunIdAndPersonIdAndOrgId(bracketId, personId, orgId)).thenReturn(Optional.empty());
        when(bracketResultRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(divisionRunRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        List<DivisionRun> finalized = bracketResultService.autoFinalizeUncontested(orgId, tournamentId);
        assertEquals(1, finalized.size());
        assertEquals("COMPLETED", finalized.get(0).getStatus());
    }
}
