package com.kahua.tournament.service;

import com.kahua.tournament.entity.BracketResult;
import com.kahua.tournament.entity.CompetitorEntry;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.repository.BracketResultRepository;
import com.kahua.tournament.repository.CompetitorEntryRepository;
import com.kahua.tournament.repository.DivisionRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BracketResultService {

    private final BracketResultRepository bracketResultRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final TrackerEventClient trackerEventClient;

    @Transactional
    public BracketResult recordResult(UUID orgId, UUID divisionRunId, UUID personId, int placement) {
        if (placement < 1 || placement > 4) {
            throw new IllegalArgumentException("Placement must be between 1 and 4");
        }
        divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));

        return bracketResultRepository.findByDivisionRunIdAndPersonIdAndOrgId(divisionRunId, personId, orgId)
            .map(existing -> {
                existing.setPlacement(placement);
                existing.setRecordedAtUtc(Instant.now());
                return bracketResultRepository.save(existing);
            })
            .orElseGet(() -> bracketResultRepository.save(BracketResult.builder()
                .orgId(orgId)
                .divisionRunId(divisionRunId)
                .personId(personId)
                .placement(placement)
                .build()));
    }

    @Transactional
    public List<BracketResult> recordBatchResults(UUID orgId, UUID divisionRunId, List<Map<String, Object>> items) {
        List<BracketResult> saved = new ArrayList<>();
        for (Map<String, Object> item : items) {
            UUID personId = UUID.fromString(String.valueOf(item.get("personId")));
            int placement = ((Number) item.get("placement")).intValue();
            saved.add(recordResult(orgId, divisionRunId, personId, placement));
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public List<BracketResult> getResultsForBracket(UUID orgId, UUID divisionRunId) {
        return bracketResultRepository.findByDivisionRunIdAndOrgIdOrderByPlacementAsc(divisionRunId, orgId);
    }

    /**
     * Returns a structured podium summary for a bracket, supporting both single bronze
     * and dual-bronze (two #3 placements) configurations.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getPodiumForBracket(UUID orgId, UUID divisionRunId) {
        List<BracketResult> results = getResultsForBracket(orgId, divisionRunId);
        List<BracketResult> first = results.stream().filter(r -> r.getPlacement() == 1).toList();
        List<BracketResult> second = results.stream().filter(r -> r.getPlacement() == 2).toList();
        List<BracketResult> third = results.stream().filter(r -> r.getPlacement() == 3).toList();
        List<BracketResult> fourth = results.stream().filter(r -> r.getPlacement() == 4).toList();
        return Map.of(
            "divisionRunId", divisionRunId,
            "dualBronze", third.size() >= 2,
            "first", first,
            "second", second,
            "third", third,
            "fourth", fourth,
            "results", results
        );
    }

    /**
     * Returns tournament results. Excludes exhibition brackets by default per locked design decision,
     * while remaining parameterized via includeExhibition for future configurability.
     */
    @Transactional(readOnly = true)
    public List<BracketResult> getResultsForTournament(UUID orgId, UUID tournamentId, boolean includeExhibition) {
        List<UUID> bracketIds = divisionRunRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId)
            .stream()
            .filter(b -> includeExhibition || !b.isExhibition())
            .map(DivisionRun::getId)
            .toList();
        if (bracketIds.isEmpty()) {
            return List.of();
        }
        return bracketResultRepository.findByDivisionRunIdInAndOrgIdOrderByPlacementAsc(bracketIds, orgId);
    }

    @Transactional
    public DivisionRun finalizeBracket(UUID orgId, UUID divisionRunId) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));
        List<BracketResult> results = bracketResultRepository
            .findByDivisionRunIdAndOrgIdOrderByPlacementAsc(divisionRunId, orgId);
        boolean hasFirstPlace = results.stream().anyMatch(r -> r.getPlacement() == 1);
        if (!hasFirstPlace) {
            throw new IllegalStateException("At least a 1st place result is required to finalize a bracket");
        }
        bracket.setStatus("COMPLETED");
        bracket.setUpdatedAtUtc(Instant.now());
        DivisionRun saved = divisionRunRepository.save(bracket);
        UUID divId = saved.getDivisionId() != null ? saved.getDivisionId() : saved.getId();
        trackerEventClient.emitBracketHop(
            orgId, divId, saved.getId(), "COMPLETED", "COMPLETE", "COMPLETED",
            null, "SYSTEM", List.of("SYSTEM"),
            "BRACKET_FINALIZED", "Bracket finalized",
            "finalize:" + saved.getId(),
            null, Map.of("bracketId", saved.getId().toString(), "placementCount", results.size(), "status", "COMPLETED")
        );
        trackerEventClient.emitDivisionHop(
            orgId, saved.getTournamentId(), divId, "COMPLETED", "COMPLETE", "COMPLETED",
            null, "SYSTEM", List.of("SYSTEM"),
            "DIVISION_FINALIZED", "Division results finalized",
            "finalize:" + saved.getId(),
            null, Map.of("divisionId", divId.toString(), "divisionRunId", saved.getId().toString(), "status", "COMPLETED")
        );
        return saved;
    }

    @Transactional
    public List<DivisionRun> autoFinalizeUncontested(UUID orgId, UUID tournamentId) {
        List<DivisionRun> activeBrackets = divisionRunRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId);
        List<DivisionRun> finalized = new ArrayList<>();

        for (DivisionRun bracket : activeBrackets) {
            if ("COMPLETED".equalsIgnoreCase(bracket.getStatus())) {
                continue;
            }
            List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(bracket.getId());
            List<UUID> uniquePersons = entries.stream()
                .map(CompetitorEntry::getPersonId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
            if (uniquePersons.size() == 1) {
                recordResult(orgId, bracket.getId(), uniquePersons.get(0), 1);
                bracket.setStatus("COMPLETED");
                bracket.setUpdatedAtUtc(Instant.now());
                DivisionRun saved = divisionRunRepository.save(bracket);
                finalized.add(saved);
                UUID divId = saved.getDivisionId() != null ? saved.getDivisionId() : saved.getId();
                trackerEventClient.emitBracketHop(
                    orgId, divId, saved.getId(), "COMPLETED", "COMPLETE", "COMPLETED",
                    null, "SYSTEM", List.of("SYSTEM"),
                    "AUTO_FINALIZED_UNCONTESTED", "Uncontested bracket finalized",
                    "auto-finalize:" + saved.getId(),
                    null, Map.of("bracketId", saved.getId().toString(), "status", "COMPLETED")
                );
                trackerEventClient.emitDivisionHop(
                    orgId, saved.getTournamentId() != null ? saved.getTournamentId() : tournamentId, divId, "COMPLETED", "COMPLETE", "COMPLETED",
                    null, "SYSTEM", List.of("SYSTEM"),
                    "AUTO_FINALIZED_UNCONTESTED", "Uncontested division finalized",
                    "auto-finalize:" + saved.getId(),
                    null, Map.of("divisionId", divId.toString(), "divisionRunId", saved.getId().toString(), "status", "COMPLETED")
                );
            }
        }
        return finalized;
    }

    @Transactional
    public void deleteResult(UUID orgId, UUID resultId) {
        BracketResult result = bracketResultRepository.findByIdAndOrgId(resultId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Result not found"));
        bracketResultRepository.delete(result);
    }

    @Transactional
    public void clearBracketResults(UUID orgId, UUID divisionRunId) {
        bracketResultRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);
    }
}
