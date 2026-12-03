package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ScheduleService {

    private final TournamentRepository tournamentRepository;
    private final RingRepository ringRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;

    @Transactional
    public List<Map<String, Object>> generateSchedule(UUID orgId, UUID tournamentId) {
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));

        int defaultDuration = tournament.getDefaultMatchDurationInMinutes() > 0
            ? tournament.getDefaultMatchDurationInMinutes()
            : 4;
        Instant baseStart = tournament.getStartsAtUtc() != null ? tournament.getStartsAtUtc() : Instant.now();

        List<Ring> rings = ringRepository.findByTournamentIdOrderByDisplayOrderAsc(tournamentId).stream()
            .filter(Ring::isActive)
            .toList();

        List<Map<String, Object>> ringSchedules = new ArrayList<>();
        for (Ring ring : rings) {
            List<DivisionRun> assigned = divisionRunRepository.findByRingIdOrderBySequenceOrderAsc(ring.getId()).stream()
                .filter(DivisionRun::isActive)
                .toList();

            Instant cursor = baseStart;
            List<Map<String, Object>> slots = new ArrayList<>();
            int order = 1;

            for (DivisionRun run : assigned) {
                run.setSequenceOrder(order++);
                divisionRunRepository.save(run);

                int competitorCount = (int) competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(run.getId())
                    .stream().map(CompetitorEntry::getPersonId).filter(Objects::nonNull).distinct().count();
                if (competitorCount == 0) {
                    competitorCount = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(run.getId()).size();
                }

                int matchCount;
                long durationMinutes;
                if (competitorCount <= 1) {
                    matchCount = competitorCount;
                    durationMinutes = competitorCount == 1 ? Math.max(1L, (long) Math.ceil(defaultDuration / 2.0)) : 0L;
                } else {
                    List<MatchOrHeat> matches = matchOrHeatRepository
                        .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(run.getId());
                    matchCount = (int) matches.stream()
                        .filter(m -> m.getCompetitor1PersonId() != null && m.getCompetitor2PersonId() != null)
                        .count();
                    if (matchCount == 0 && !matches.isEmpty()) {
                        matchCount = matches.size();
                    }
                    durationMinutes = (long) matchCount * defaultDuration;
                }

                Instant start = cursor;
                Instant end = start.plus(durationMinutes, ChronoUnit.MINUTES);
                cursor = end;

                Map<String, Object> slot = new LinkedHashMap<>();
                slot.put("divisionRunId", run.getId());
                slot.put("name", run.getDisplayName() != null ? run.getDisplayName() : run.getName());
                slot.put("sequenceOrder", run.getSequenceOrder());
                slot.put("competitorCount", competitorCount);
                slot.put("matchCount", matchCount);
                slot.put("estimatedDurationInMinutes", durationMinutes);
                slot.put("estimatedStartTime", start.toString());
                slot.put("estimatedEndTime", end.toString());
                slots.add(slot);
            }

            Map<String, Object> ringSchedule = new LinkedHashMap<>();
            ringSchedule.put("ringId", ring.getId());
            ringSchedule.put("ringName", ring.getDisplayName() != null ? ring.getDisplayName() : ring.getName());
            ringSchedule.put("slots", slots);
            ringSchedules.add(ringSchedule);
        }
        return ringSchedules;
    }

    @Transactional
    public void reorderRingDivisions(UUID orgId, UUID ringId, List<UUID> orderedDivisionRunIds) {
        ringRepository.findByIdAndOrgId(ringId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        int order = 1;
        for (UUID divRunId : orderedDivisionRunIds) {
            DivisionRun run = divisionRunRepository.findByIdAndOrgId(divRunId, orgId)
                .orElseThrow(() -> new IllegalArgumentException("Bracket not found: " + divRunId));
            run.setRingId(ringId);
            run.setSequenceOrder(order++);
            run.setUpdatedAtUtc(Instant.now());
            divisionRunRepository.save(run);
        }
    }
}
