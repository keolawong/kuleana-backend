package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.BatchScoreEventRequest;
import com.kahua.tournament.dto.ScoreDtos.BatchScoreEventResponse;
import com.kahua.tournament.entity.CompetitorEntry;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.entity.PendingRosterChange;
import com.kahua.tournament.repository.CompetitorEntryRepository;
import com.kahua.tournament.repository.DivisionRunRepository;
import com.kahua.tournament.repository.PendingRosterChangeRepository;
import com.kahua.tournament.service.ScoreMutationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.util.*;

@RestController
@RequestMapping("/api/internal/tournaments")
@RequiredArgsConstructor
public class InternalTournamentController {

    private final ScoreMutationService scoreMutationService;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final PendingRosterChangeRepository pendingRosterChangeRepository;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    @PostMapping("/{tournamentId}/events/batch")
    public ResponseEntity<BatchScoreEventResponse> ingestFromVenueHub(
        @PathVariable UUID tournamentId,
        @RequestHeader("X-Internal-Api-Key") String apiKey,
        @RequestHeader("X-Org-Id") UUID orgId,
        @Valid @RequestBody BatchScoreEventRequest request
    ) {
        verifyApiKey(apiKey);
        return ResponseEntity.ok(scoreMutationService.processBatch(orgId, tournamentId, null, request));
    }

    @PostMapping("/{tournamentId}/registration-webhook")
    public ResponseEntity<?> handleRegistrationWebhook(
        @PathVariable UUID tournamentId,
        @RequestHeader("X-Internal-Api-Key") String apiKey,
        @RequestHeader("X-Org-Id") UUID orgId,
        @RequestBody Map<String, Object> body
    ) {
        verifyApiKey(apiKey);
        UUID optionId = UUID.fromString((String) body.get("optionId"));
        UUID submissionId = UUID.fromString((String) body.get("submissionId"));
        String changeType = (String) body.get("changeType");

        List<DivisionRun> runs = divisionRunRepository.findByTournamentIdAndSourceOptionId(tournamentId, optionId);
        for (DivisionRun run : runs) {
            pendingRosterChangeRepository.save(PendingRosterChange.builder()
                .orgId(orgId)
                .tournamentId(tournamentId)
                .divisionRunId(run.getId())
                .sourceSubmissionId(submissionId)
                .changeType(changeType)
                .payloadJson((JsonNode) body.getOrDefault("payload", null))
                .status("PENDING")
                .build());
        }
        return ResponseEntity.ok(Map.of("recorded", runs.size()));
    }

    @PostMapping("/{tournamentId}/seed-fake-competitors")
    @Transactional
    public ResponseEntity<Map<String, Object>> seedFakeCompetitors(
        @PathVariable UUID tournamentId,
        @RequestHeader("X-Internal-Api-Key") String apiKey
    ) {
        verifyApiKey(apiKey);
        String[] firstNames = {"Kai", "Maya", "Liam", "Sofia", "Noah", "Aria", "Ethan", "Zoe", "Lucas", "Chloe", "Mason", "Nora", "Leo", "Elena", "Aiden", "Mila"};
        String[] lastNames = {"Tanaka", "Silva", "Patel", "Kim", "Reyes", "Nakamura", "Lopez", "Chen", "Kahananui", "Morales", "Sato", "Garcia", "Wong", "Cruz", "Rivera", "Park"};
        String[] clubs = {"Sandia Martial Arts", "Rio Grande Dojo", "Duke City TKD", "Albuquerque Karate", "Santa Fe Budokan", "Mesa Verde Academy"};

        Random rng = new Random();
        List<DivisionRun> divisions = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId);
        int totalAdded = 0;
        int compNum = 101;
        Map<String, Integer> perDivision = new LinkedHashMap<>();

        for (DivisionRun div : divisions) {
            List<CompetitorEntry> existing = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(div.getId());
            if (!existing.isEmpty()) {
                perDivision.put(div.getName(), existing.size());
                continue;
            }
            int count = 2 + rng.nextInt(15); // 2 to 16 inclusive
            for (int s = 1; s <= count; s++) {
                String fn = firstNames[rng.nextInt(firstNames.length)];
                String ln = lastNames[rng.nextInt(lastNames.length)];
                String club = clubs[rng.nextInt(clubs.length)];
                competitorEntryRepository.save(CompetitorEntry.builder()
                    .orgId(div.getOrgId())
                    .divisionRunId(div.getId())
                    .competitorNumber(compNum++)
                    .displayName(fn + " " + ln)
                    .publicDisplayName(fn + " " + ln.charAt(0) + ".")
                    .clubOrTeam(club)
                    .seed(s)
                    .status("CHECKED_IN")
                    .build());
                totalAdded++;
            }
            perDivision.put(div.getId() + " (" + div.getName() + ")", count);
        }

        return ResponseEntity.ok(Map.of("totalAdded", totalAdded, "divisions", perDivision));
    }

    private void verifyApiKey(String provided) {
        if (internalApiKey == null || !internalApiKey.equals(provided)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal API key");
        }
    }
}
