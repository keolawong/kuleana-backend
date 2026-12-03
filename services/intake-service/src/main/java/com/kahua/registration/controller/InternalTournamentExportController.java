package com.kahua.registration.controller;

import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.util.*;

@RestController
@RequestMapping("/api/internal/registration")
@RequiredArgsConstructor
public class InternalTournamentExportController {

    private final RegistrationFormRepository formRepository;
    private final RegistrationFormVersionRepository versionRepository;
    private final RegistrationOptionRepository optionRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final RegistrationSubmissionSelectionRepository selectionRepository;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    public record RosterCompetitorDto(
        UUID submissionId,
        String displayName,
        String publicDisplayName,
        String clubOrTeam,
        String firstName,
        String lastName,
        String email,
        String dateOfBirth,
        Double weight,
        Double height,
        String gender,
        String rankName,
        String schoolName,
        String membershipId,
        String updatedAtUtc
    ) {}

    public record RosterDivisionDto(
        UUID optionId,
        String label,
        List<RosterCompetitorDto> competitors
    ) {}

    public record TournamentRosterExportDto(
        UUID formId,
        UUID orgId,
        String title,
        List<RosterDivisionDto> divisions
    ) {}

    @GetMapping("/forms/{formId}/roster")
    public ResponseEntity<TournamentRosterExportDto> exportRoster(
        @PathVariable UUID formId,
        @RequestHeader("X-Internal-Api-Key") String apiKey
    ) {
        if (internalApiKey == null || !internalApiKey.equals(apiKey)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal API key");
        }

        RegistrationForm form = formRepository.findById(formId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Form not found"));

        List<RegistrationFormVersion> versions = versionRepository.findByFormIdOrderByVersionDesc(formId);
        if (versions.isEmpty()) {
            return ResponseEntity.ok(new TournamentRosterExportDto(form.getId(), form.getOrgId(), form.getTitle(), List.of()));
        }
        RegistrationFormVersion latest = versions.stream()
            .filter(v -> v.getVersion() > 0)
            .findFirst()
            .orElse(versions.getFirst());

        List<RegistrationOption> options = optionRepository.findByFormVersionIdOrderBySortOrderAsc(latest.getId());
        List<RegistrationSubmission> submissions = submissionRepository
            .findByOrgIdAndFormIdOrderByCreatedAtUtcDesc(form.getOrgId(), formId)
            .stream()
            .filter(s -> s.getStatus() == SubmissionStatus.SUBMITTED)
            .toList();

        Map<UUID, List<RosterCompetitorDto>> byOption = new LinkedHashMap<>();
        for (RegistrationOption opt : options) {
            byOption.put(opt.getId(), new ArrayList<>());
        }

        for (RegistrationSubmission sub : submissions) {
            String fullName = extractFullName(sub);
            String publicName = toPublicDisplayName(fullName);
            String club = extractClub(sub);
            JsonNode profile = sub.getParticipantProfileJson();
            JsonNode answers = sub.getAnswersJson();
            String firstName = textField(profile, "firstName", "");
            String lastName = textField(profile, "lastName", "");
            String email = textField(profile, "email", null);
            String dob = textField(profile, "dateOfBirth", textField(answers, "dateOfBirth", null));
            Double weight = numberField(answers, "weight", numberField(profile, "weight", null));
            Double height = numberField(answers, "height", numberField(profile, "height", null));
            String gender = textField(profile, "gender", textField(answers, "gender", null));
            String rankName = textField(answers, "rank", textField(answers, "belt", null));
            String membershipId = textField(answers, "membershipId", textField(profile, "membershipId", null));
            String updated = sub.getUpdatedAtUtc() != null ? sub.getUpdatedAtUtc().toString() : null;

            List<RegistrationSubmissionSelection> sels = selectionRepository
                .findBySubmissionIdAndStatus(sub.getId(), SelectionStatus.ACTIVE);
            for (RegistrationSubmissionSelection sel : sels) {
                List<RosterCompetitorDto> list = byOption.get(sel.getOption().getId());
                if (list != null) {
                    list.add(new RosterCompetitorDto(
                        sub.getId(), fullName, publicName, club,
                        firstName, lastName, email, dob, weight, height,
                        gender, rankName, club, membershipId, updated
                    ));
                }
            }
        }

        List<RosterDivisionDto> divisions = options.stream()
            .map(opt -> new RosterDivisionDto(opt.getId(), opt.getLabel(), byOption.getOrDefault(opt.getId(), List.of())))
            .toList();

        return ResponseEntity.ok(new TournamentRosterExportDto(form.getId(), form.getOrgId(), form.getTitle(), divisions));
    }

    private String extractFullName(RegistrationSubmission sub) {
        JsonNode profile = sub.getParticipantProfileJson();
        if (profile != null) {
            String first = profile.has("firstName") ? profile.get("firstName").asString("") : "";
            String last = profile.has("lastName") ? profile.get("lastName").asString("") : "";
            String combined = (first + " " + last).trim();
            if (!combined.isEmpty()) return combined;
            if (profile.has("name")) return profile.get("name").asString("Competitor");
        }
        return "Competitor";
    }

    private static String textField(JsonNode node, String key, String fallback) {
        if (node != null && node.has(key) && !node.get(key).isNull()) {
            String v = node.get(key).asString("");
            if (!v.isBlank()) return v.trim();
        }
        return fallback;
    }

    private static Double numberField(JsonNode node, String key, Double fallback) {
        if (node != null && node.has(key) && !node.get(key).isNull()) {
            try {
                return Double.parseDouble(node.get(key).asString(""));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private String extractClub(RegistrationSubmission sub) {
        JsonNode answers = sub.getAnswersJson();
        if (answers != null) {
            if (answers.has("club")) return answers.get("club").asString(null);
            if (answers.has("dojo")) return answers.get("dojo").asString(null);
            if (answers.has("school")) return answers.get("school").asString(null);
        }
        return null;
    }

    public static String toPublicDisplayName(String fullName) {
        if (fullName == null || fullName.isBlank()) return "Competitor";
        String[] parts = fullName.trim().split("\\s+");
        if (parts.length == 1) return parts[0];
        return parts[0] + " " + Character.toUpperCase(parts[parts.length - 1].charAt(0)) + ".";
    }
}
