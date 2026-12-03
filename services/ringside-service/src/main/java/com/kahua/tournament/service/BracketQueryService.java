package com.kahua.tournament.service;

import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.repository.CompetitorEntryRepository;
import com.kahua.tournament.repository.DivisionRunRepository;
import com.kahua.tournament.repository.MatchOrHeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BracketQueryService {

    public record ETagResult<T>(T payload, String etag) {}

    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;

    @Transactional(readOnly = true)
    public ETagResult<Map<String, Object>> listBracketsPage(
        UUID tournamentId,
        UUID orgId,
        String query,
        int page,
        int size
    ) {
        String trimmedQ = query == null ? "" : query.trim();
        Page<DivisionRun> runPage = divisionRunRepository.searchActiveBrackets(
            tournamentId, orgId, trimmedQ, PageRequest.of(page, size)
        );
        List<Map<String, Object>> items = attachCounts(runPage.getContent());
        Map<String, Object> body = Map.of(
            "items", items,
            "page", runPage.getNumber(),
            "size", runPage.getSize(),
            "totalElements", runPage.getTotalElements(),
            "totalPages", runPage.getTotalPages()
        );
        String etag = computeWeakEtag(runPage.getTotalElements(), runPage.getNumber(), runPage.getSize(), runPage.getContent(), items);
        return new ETagResult<>(body, etag);
    }

    @Transactional(readOnly = true)
    public ETagResult<List<Map<String, Object>>> listBracketsAll(UUID tournamentId, UUID orgId) {
        List<DivisionRun> runs = divisionRunRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId);
        List<Map<String, Object>> items = attachCounts(runs);
        String etag = computeWeakEtag(runs.size(), 0, runs.size(), runs, items);
        return new ETagResult<>(items, etag);
    }

    private List<Map<String, Object>> attachCounts(List<DivisionRun> runs) {
        if (runs.isEmpty()) {
            return List.of();
        }
        List<UUID> runIds = runs.stream().map(DivisionRun::getId).toList();
        Map<UUID, Long> compCounts = new HashMap<>(runIds.size() * 2);
        for (Object[] row : competitorEntryRepository.countByDivisionRunIdIn(runIds)) {
            compCounts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        Map<UUID, Long> matchCounts = new HashMap<>(runIds.size() * 2);
        for (Object[] row : matchOrHeatRepository.countByDivisionRunIdIn(runIds)) {
            matchCounts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        List<Map<String, Object>> payload = new ArrayList<>(runs.size());
        for (DivisionRun run : runs) {
            payload.add(Map.of(
                "bracket", run,
                "competitorCount", compCounts.getOrDefault(run.getId(), 0L),
                "matchCount", matchCounts.getOrDefault(run.getId(), 0L)
            ));
        }
        return payload;
    }

    private static String computeWeakEtag(
        long total,
        int page,
        int size,
        List<DivisionRun> runs,
        List<Map<String, Object>> items
    ) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((total + "|" + page + "|" + size + "|").getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < runs.size(); i++) {
                DivisionRun r = runs.get(i);
                Map<String, Object> item = items.get(i);
                md.update(String.valueOf(r.getId()).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(r.getStatus()).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(r.getRingId()).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(r.getUpdatedAtUtc()).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(item.get("competitorCount")).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(item.get("matchCount")).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ';');
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return "W/\"" + hex + "\"";
        } catch (Exception e) {
            return "W/\"" + total + "-" + page + "-" + runs.size() + "\"";
        }
    }
}
