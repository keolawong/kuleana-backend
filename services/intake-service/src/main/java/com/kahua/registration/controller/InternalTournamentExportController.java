package com.kahua.registration.controller;

import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import com.kahua.registration.service.RingsideTournamentSyncAdapter;
import com.kuleanasystems.security.InternalApiKeyValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
public class InternalTournamentExportController {

    private final RegistrationFormRepository formRepository;
    private final RegistrationFormVersionRepository versionRepository;
    private final RegistrationJobRepository jobRepository;
    private final RegistrationOptionRepository optionRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final RegistrationSubmissionSelectionRepository selectionRepository;
    private final RingsideTournamentSyncAdapter ringsideTournamentSyncAdapter;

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
        if (!InternalApiKeyValidator.isValid(internalApiKey, apiKey)) {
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

    public record IntakeEventOptionDto(
        UUID optionId,
        String label,
        String externalRefId
    ) {}

    public record IntakeEventDto(
        UUID formId,
        UUID orgId,
        String formTitle,
        UUID jobId,
        String externalJobRef,
        String title,
        String description,
        Integer minAge,
        Integer maxAge,
        String rankSelectionMode,
        JsonNode ranksJson,
        JsonNode rankCategoriesJson,
        Integer sortOrder,
        List<IntakeEventOptionDto> options
    ) {}

    public record OperationEventsExportDto(
        String operationId,
        List<IntakeEventDto> events
    ) {}

    public record FormEventsExportDto(
        UUID formId,
        UUID orgId,
        String externalEventId,
        UUID tournamentId,
        String title,
        List<String> ranks,
        List<?> rankCategories,
        List<IntakeEventDto> events
    ) {}

    @GetMapping("/operations/{operationId}/events")
    public ResponseEntity<OperationEventsExportDto> exportOperationEvents(
        @PathVariable String operationId,
        @RequestParam(value = "orgId", required = false) UUID orgId,
        @RequestHeader(value = "X-Internal-Api-Key", required = false) String apiKey,
        @RequestHeader(value = "X-Internal-Task-Key", required = false) String taskKey
    ) {
        validateInternalKey(apiKey, taskKey);
        List<RegistrationForm> forms = orgId != null
            ? formRepository.findByOrgIdAndExternalEventIdOrderByCreatedAtUtcDesc(orgId, operationId)
            : formRepository.findByExternalEventIdOrderByCreatedAtUtcDesc(operationId);

        List<IntakeEventDto> events = new ArrayList<>();
        for (RegistrationForm form : forms) {
            if (Boolean.FALSE.equals(form.getIsActive())) {
                continue;
            }
            events.addAll(extractEventsForForm(form));
        }
        return ResponseEntity.ok(new OperationEventsExportDto(operationId, events));
    }

    @GetMapping("/forms/{formId}/events")
    public ResponseEntity<FormEventsExportDto> exportFormEvents(
        @PathVariable UUID formId,
        @RequestHeader(value = "X-Internal-Api-Key", required = false) String apiKey,
        @RequestHeader(value = "X-Internal-Task-Key", required = false) String taskKey
    ) {
        validateInternalKey(apiKey, taskKey);
        RegistrationForm form = formRepository.findById(formId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Form not found"));
        List<IntakeEventDto> events = extractEventsForForm(form);
        return ResponseEntity.ok(new FormEventsExportDto(
            form.getId(),
            form.getOrgId(),
            form.getExternalEventId(),
            form.getTournamentId(),
            form.getTitle(),
            form.getRanksJson() != null ? form.getRanksJson() : List.of(),
            form.getRankCategoriesJson() != null ? form.getRankCategoriesJson() : List.of(),
            events
        ));
    }

    public record ReplayRingsideSyncRequest(
        UUID orgId,
        UUID tournamentId,
        UUID formId,
        String operationId
    ) {}

    public record ReplayRingsideSyncSummary(
        int formsScanned,
        int submissionsScanned,
        int syncedCount,
        int skippedCount,
        int failedCount
    ) {}

    @PostMapping("/replay-ringside-sync")
    public ResponseEntity<ReplayRingsideSyncSummary> replayRingsideSync(
        @RequestHeader(value = "X-Internal-Api-Key", required = false) String apiKey,
        @RequestHeader(value = "X-Internal-Task-Key", required = false) String taskKey,
        @RequestBody ReplayRingsideSyncRequest req
    ) {
        validateInternalKey(apiKey, taskKey);
        if (req == null || req.orgId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "orgId is required");
        }

        Map<UUID, RegistrationForm> matchedForms = new LinkedHashMap<>();
        if (req.formId() != null) {
            formRepository.findById(req.formId())
                .filter(f -> req.orgId().equals(f.getOrgId()))
                .ifPresent(f -> matchedForms.put(f.getId(), f));
        }
        if (req.tournamentId() != null) {
            for (RegistrationForm f : formRepository.findByOrgIdAndTournamentId(req.orgId(), req.tournamentId())) {
                matchedForms.putIfAbsent(f.getId(), f);
            }
        }
        if (req.operationId() != null && !req.operationId().isBlank()) {
            for (RegistrationForm f : formRepository.findByOrgIdAndExternalEventIdOrderByCreatedAtUtcDesc(
                req.orgId(), req.operationId().trim())) {
                matchedForms.putIfAbsent(f.getId(), f);
            }
        }

        int submissionsScanned = 0;
        int syncedCount = 0;
        int skippedCount = 0;
        int failedCount = 0;

        for (RegistrationForm form : matchedForms.values()) {
            if (Boolean.FALSE.equals(form.getIsActive())) {
                continue;
            }
            List<RegistrationSubmission> submissions = submissionRepository
                .findByFormIdAndStatusIn(form.getId(), List.of(SubmissionStatus.SUBMITTED));
            for (RegistrationSubmission sub : submissions) {
                submissionsScanned++;
                try {
                    boolean synced = ringsideTournamentSyncAdapter.syncSubmissionEntity(sub, "SUBMISSION_BACKFILL");
                    if (synced) {
                        syncedCount++;
                    } else {
                        skippedCount++;
                    }
                } catch (Exception ex) {
                    failedCount++;
                    log.warn("Failed to backfill submission {} to ringside: {}", sub.getId(), ex.getMessage());
                }
            }
        }

        return ResponseEntity.ok(new ReplayRingsideSyncSummary(
            matchedForms.size(),
            submissionsScanned,
            syncedCount,
            skippedCount,
            failedCount
        ));
    }

    private void validateInternalKey(String apiKey, String taskKey) {
        String provided = apiKey != null && !apiKey.isBlank() ? apiKey : taskKey;
        if (!InternalApiKeyValidator.isValid(internalApiKey, provided)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal API key");
        }
    }

    private List<IntakeEventDto> extractEventsForForm(RegistrationForm form) {
        List<RegistrationFormVersion> versions = versionRepository.findByFormIdOrderByVersionDesc(form.getId());
        if (versions.isEmpty()) {
            return List.of();
        }
        RegistrationFormVersion latest = versions.stream()
            .filter(v -> v.getVersion() > 0)
            .findFirst()
            .orElse(versions.getFirst());

        List<RegistrationJob> jobs = jobRepository.findByFormVersionIdOrderBySortOrderAsc(latest.getId());
        List<RegistrationOption> options = optionRepository.findByFormVersionIdOrderBySortOrderAsc(latest.getId());
        Map<UUID, List<IntakeEventOptionDto>> optionsByJobId = new HashMap<>();
        for (RegistrationOption opt : options) {
            if (opt.getJob() != null) {
                optionsByJobId.computeIfAbsent(opt.getJob().getId(), k -> new ArrayList<>())
                    .add(new IntakeEventOptionDto(opt.getId(), opt.getLabel(), opt.getExternalRefId()));
            }
        }

        List<IntakeEventDto> result = new ArrayList<>();
        for (RegistrationJob job : jobs) {
            String jobRef = job.getExternalJobRef() != null && !job.getExternalJobRef().isBlank()
                ? job.getExternalJobRef()
                : job.getId().toString();
            result.add(new IntakeEventDto(
                form.getId(),
                form.getOrgId(),
                form.getTitle(),
                job.getId(),
                jobRef,
                job.getTitle(),
                job.getDescription(),
                job.getMinAge(),
                job.getMaxAge(),
                job.getRankSelectionMode(),
                job.getRanksJson(),
                job.getRankCategoriesJson(),
                job.getSortOrder(),
                optionsByJobId.getOrDefault(job.getId(), List.of())
            ));
        }
        return result;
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
