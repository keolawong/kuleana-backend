package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class IntakeIntegrationService {

    private final TournamentRepository tournamentRepository;
    private final TournamentModuleRepository moduleRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final DivisionRepository divisionRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final PersonRepository personRepository;
    private final SchoolRepository schoolRepository;
    private final RankRepository rankRepository;
    private final RankGroupRankRepository rankGroupRankRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final PendingRosterChangeRepository pendingRosterChangeRepository;
    private final DivisionService divisionService;
    private final DivisionAssignmentService divisionAssignmentService;
    private final DivisionAssignmentRepository divisionAssignmentRepository;
    private final BracketService bracketService;
    private final TrackerEventClient trackerEventClient;
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;

    @Value("${tournament.registration-base-url:http://localhost:8084}")
    private String registrationBaseUrl;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    public record SelectionItem(
        UUID optionId,
        String optionLabel,
        String externalRefId,
        String externalJobRef,
        String jobTitle
    ) {}

    public record IntakeSyncRequest(
        UUID orgId,
        UUID formId,
        UUID tournamentId,
        String operationId,
        UUID submissionId,
        String eventType,
        String status,
        boolean waiverVerified,
        String firstName,
        String lastName,
        String email,
        String dateOfBirth,
        Double weight,
        Double height,
        String gender,
        String rankName,
        String schoolName,
        String city,
        String state,
        String membershipId,
        JsonNode customAttributes,
        List<SelectionItem> selections
    ) {}

    @Transactional
    public Map<String, Object> processIntakeSync(IntakeSyncRequest req) {
        if (req.orgId() == null || req.submissionId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "orgId and submissionId are required");
        }

        List<Tournament> targets = resolveTargetTournaments(req);
        if (targets.isEmpty()) {
            log.info("No ringside tournament linked for submission {} (formId={}, operationId={}, tournamentId={})",
                req.submissionId(), req.formId(), req.operationId(), req.tournamentId());
            return Map.of("status", "SKIPPED_NO_TOURNAMENT");
        }

        boolean isCancelled = "SUBMISSION_CANCELLED".equalsIgnoreCase(req.eventType())
            || "CANCELLED".equalsIgnoreCase(req.status());

        if (!isCancelled && !req.waiverVerified()) {
            log.info("Skipping active slotting for submission {} until waiver is verified", req.submissionId());
            return Map.of("status", "SKIPPED_WAIVER_UNVERIFIED");
        }

        Person person = upsertPersonAndSchool(req);

        int autoSlottedCount = 0;
        int unmatchedCount = 0;
        int frozenCount = 0;
        int cancelledCount = 0;

        for (Tournament tournament : targets) {
            if (isCancelled) {
                cancelledCount += handleCancellation(req.orgId(), tournament, person, req.submissionId());
                continue;
            }

            List<SelectionItem> selections = req.selections() != null ? req.selections() : List.of();
            for (SelectionItem sel : selections) {
                TournamentModule module = resolveOrCreateModule(req.orgId(), tournament, req.formId(), sel);
                upsertModuleCompetitor(req.orgId(), module.getId(), person.getId());
                divisionAssignmentService.evaluateAndUpsertForPersonInModule(
                    req.orgId(), tournament.getId(), module.getId(), person.getId(), null);

                DivisionAssignment assignment = divisionAssignmentRepository
                    .findByOrgIdAndTournamentIdAndModuleIdAndPersonId(
                        req.orgId(), tournament.getId(), module.getId(), person.getId())
                    .orElse(null);

                List<Division> matchingDivisions;
                if (assignment != null && assignment.getDivisionId() != null
                        && (DivisionAssignment.STATUS_ASSIGNED.equals(assignment.getStatus())
                            || DivisionAssignment.STATUS_MANUAL_OVERRIDE.equals(assignment.getStatus()))) {
                    matchingDivisions = divisionRepository.findByIdAndOrgId(assignment.getDivisionId(), req.orgId())
                        .map(List::of).orElse(List.of());
                } else {
                    matchingDivisions = List.of();
                }

                if (matchingDivisions.isEmpty()) {
                    String changeReason = assignment != null && assignment.getReason() != null
                        ? assignment.getReason()
                        : "No active division matched competitor profile";
                    String changeType = assignment != null && DivisionAssignment.STATUS_CONFLICT.equals(assignment.getStatus())
                        ? "CONFLICT_COMPETITOR"
                        : "UNMATCHED_COMPETITOR";
                    pendingRosterChangeRepository.save(PendingRosterChange.builder()
                        .orgId(req.orgId())
                        .tournamentId(tournament.getId())
                        .moduleId(module.getId())
                        .personId(person.getId())
                        .sourceSubmissionId(req.submissionId())
                        .changeType(changeType)
                        .status("PENDING")
                        .payloadJson(objectMapper.valueToTree(Map.of(
                            "personId", person.getId().toString(),
                            "displayName", (person.getFirstName() + " " + person.getLastName()).trim(),
                            "moduleId", module.getId().toString(),
                            "moduleName", module.getDisplayName() != null ? module.getDisplayName() : module.getName(),
                            "reason", changeReason
                        )))
                        .build());
                    unmatchedCount++;
                    continue;
                }

                for (Division div : matchingDivisions) {
                    List<DivisionRun> runs = divisionRunRepository.findByDivisionIdAndOrgIdAndIsActiveTrue(div.getId(), req.orgId());
                    if (runs.isEmpty()) {
                        String divName = div.getDisplayName() != null ? div.getDisplayName() : div.getName();
                        DivisionRun newRun = divisionRunRepository.save(DivisionRun.builder()
                            .orgId(req.orgId())
                            .tournamentId(tournament.getId())
                            .eventConfigId(module.getEventConfigId())
                            .divisionId(div.getId())
                            .sourceFormId(req.formId())
                            .name(divName)
                            .displayName(divName)
                            .bracketType(module.getBracketType() != null ? module.getBracketType() : "SINGLE_ELIMINATION")
                            .status("QUEUED")
                            .isActive(true)
                            .build());
                        ensureCompetitorEntry(req.orgId(), newRun.getId(), person);
                        bracketService.autoReseedForLiveRegistration(
                            req.orgId(), newRun.getId(), req.submissionId(),
                            "Auto-slotted " + person.getFirstName() + " " + person.getLastName());
                        trackerEventClient.emitDivisionHop(
                            req.orgId(), tournament.getId(), div.getId(), "ROSTER_SYNCED", "ADVANCE", newRun.getStatus(),
                            null, "SYSTEM", List.of("SYSTEM"),
                            "INTAKE_SYNC", "Division roster synced from intake-service",
                            "sync:" + req.submissionId() + ":" + newRun.getId(),
                            null, Map.of("divisionId", div.getId().toString(), "divisionRunId", newRun.getId().toString(), "submissionId", req.submissionId().toString())
                        );
                        autoSlottedCount++;
                    } else {
                        for (DivisionRun run : runs) {
                            if ("QUEUED".equalsIgnoreCase(run.getStatus())) {
                                ensureCompetitorEntry(req.orgId(), run.getId(), person);
                                bracketService.autoReseedForLiveRegistration(
                                    req.orgId(), run.getId(), req.submissionId(),
                                    "Auto-slotted " + person.getFirstName() + " " + person.getLastName());
                                trackerEventClient.emitDivisionHop(
                                    req.orgId(), run.getTournamentId() != null ? run.getTournamentId() : tournament.getId(), div.getId(), "ROSTER_SYNCED", "ADVANCE", run.getStatus(),
                                    null, "SYSTEM", List.of("SYSTEM"),
                                    "INTAKE_SYNC", "Division roster synced from intake-service",
                                    "sync:" + req.submissionId() + ":" + run.getId(),
                                    null, Map.of("divisionId", div.getId().toString(), "divisionRunId", run.getId().toString(), "submissionId", req.submissionId().toString())
                                );
                                autoSlottedCount++;
                            } else {
                                pendingRosterChangeRepository.save(PendingRosterChange.builder()
                                    .orgId(req.orgId())
                                    .tournamentId(tournament.getId())
                                    .divisionRunId(run.getId())
                                    .moduleId(module.getId())
                                    .personId(person.getId())
                                    .sourceSubmissionId(req.submissionId())
                                    .changeType("LATE_REGISTRATION")
                                    .status("PENDING")
                                    .payloadJson(objectMapper.valueToTree(Map.of(
                                        "personId", person.getId().toString(),
                                        "displayName", (person.getFirstName() + " " + person.getLastName()).trim(),
                                        "divisionRunId", run.getId().toString(),
                                        "divisionStatus", run.getStatus(),
                                        "reason", "Bracket already " + run.getStatus()
                                    )))
                                    .build());
                                frozenCount++;
                            }
                        }
                    }
                }
            }
        }

        return Map.of(
            "status", "PROCESSED",
            "personId", person.getId(),
            "autoSlottedCount", autoSlottedCount,
            "unmatchedCount", unmatchedCount,
            "frozenCount", frozenCount,
            "cancelledCount", cancelledCount
        );
    }

    @Transactional
    public List<TournamentModule> syncIntakeEvents(UUID orgId, UUID tournamentId) {
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tournament not found"));

        RestClient client = restClientBuilder.baseUrl(registrationBaseUrl).build();
        JsonNode response;
        if (tournament.getOperationId() != null) {
            response = client.get()
                .uri("/api/internal/registration/operations/{operationId}/events?orgId={orgId}",
                    tournament.getOperationId().toString(), orgId.toString())
                .header("X-Internal-Api-Key", internalApiKey)
                .retrieve()
                .body(JsonNode.class);
        } else if (tournament.getSourceFormId() != null) {
            response = client.get()
                .uri("/api/internal/registration/forms/{formId}/events",
                    tournament.getSourceFormId().toString())
                .header("X-Internal-Api-Key", internalApiKey)
                .retrieve()
                .body(JsonNode.class);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Tournament must have operationId or sourceFormId to sync Intake events");
        }

        if (response == null || !response.has("events") || !response.get("events").isArray()) {
            return List.of();
        }

        List<TournamentModule> synced = new ArrayList<>();
        for (JsonNode ev : response.get("events")) {
            String jobRef = ev.path("externalJobRef").asString(null);
            if (jobRef == null || jobRef.isBlank()) {
                jobRef = ev.path("jobId").asString(null);
            }
            if (jobRef == null || jobRef.isBlank()) {
                continue;
            }
            String title = ev.path("title").asString("Event");
            UUID formId = parseUuid(ev.path("formId").asString(null));

            final String finalJobRef = jobRef;
            TournamentModule module = moduleRepository
                .findByTournamentIdAndOrgIdAndSourceIntakeJobId(tournamentId, orgId, finalJobRef)
                .orElseGet(() -> moduleRepository.findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(tournamentId, orgId, title)
                    .orElseGet(() -> TournamentModule.builder()
                        .orgId(orgId)
                        .tournamentId(tournamentId)
                        .build()));

            module.setSourceFormId(formId);
            module.setSourceIntakeJobId(finalJobRef);
            module.setName(title);
            module.setDisplayName(title);
            ObjectNode rankCfg = objectMapper.createObjectNode();
            if (ev.has("minAge") && !ev.get("minAge").isNull()) rankCfg.set("minAge", ev.get("minAge"));
            if (ev.has("maxAge") && !ev.get("maxAge").isNull()) rankCfg.set("maxAge", ev.get("maxAge"));
            if (ev.has("rankSelectionMode")) rankCfg.set("rankSelectionMode", ev.get("rankSelectionMode"));
            if (ev.has("ranksJson")) rankCfg.set("ranks", ev.get("ranksJson"));
            if (ev.has("rankCategoriesJson")) rankCfg.set("rankCategories", ev.get("rankCategoriesJson"));
            module.setIntakeRankConfigJson(rankCfg);
            module.setUpdatedAtUtc(Instant.now());

            synced.add(moduleRepository.save(module));
        }
        return synced;
    }

    public Map<String, Object> syncIntakeRegistrations(UUID orgId, UUID tournamentId) {
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tournament not found"));

        boolean hasModuleFormLink = moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId)
            .stream()
            .anyMatch(m -> m.getSourceFormId() != null);

        if (tournament.getSourceFormId() == null && tournament.getOperationId() == null && !hasModuleFormLink) {
            Map<String, Object> unlinked = new LinkedHashMap<>();
            unlinked.put("linked", false);
            unlinked.put("message", "Tournament is not linked to an Intake form or operation. Link an Intake Form ID or Operation ID first.");
            unlinked.put("formsScanned", 0);
            unlinked.put("submissionsScanned", 0);
            unlinked.put("syncedCount", 0);
            unlinked.put("skippedCount", 0);
            unlinked.put("failedCount", 0);
            return unlinked;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orgId", orgId);
        body.put("tournamentId", tournamentId);
        if (tournament.getSourceFormId() != null) {
            body.put("formId", tournament.getSourceFormId());
        }
        if (tournament.getOperationId() != null) {
            body.put("operationId", tournament.getOperationId().toString());
        }

        RestClient client = restClientBuilder.baseUrl(registrationBaseUrl).build();
        JsonNode response;
        try {
            response = client.post()
                .uri("/api/internal/registration/replay-ringside-sync")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Api-Key", internalApiKey)
                .header("X-Internal-Task-Key", internalApiKey)
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        } catch (RestClientResponseException ex) {
            log.error("Intake replay-ringside-sync failed with HTTP {} for tournament {}: {}",
                ex.getStatusCode().value(), tournamentId, ex.getResponseBodyAsString());
            if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Intake registration sync endpoint is unavailable (404). Ensure intake-service is up to date.");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Intake service rejected registration sync (HTTP " + ex.getStatusCode().value() + ")");
        } catch (RestClientException ex) {
            log.error("Failed to reach Intake service for tournament {}: {}", tournamentId, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Unable to reach Intake service for registration sync");
        }

        if (response == null) {
            return Map.of(
                "linked", true,
                "formsScanned", 0,
                "submissionsScanned", 0,
                "syncedCount", 0,
                "skippedCount", 0,
                "failedCount", 0
            );
        }
        return Map.of(
            "linked", true,
            "formsScanned", response.path("formsScanned").asInt(0),
            "submissionsScanned", response.path("submissionsScanned").asInt(0),
            "syncedCount", response.path("syncedCount").asInt(0),
            "skippedCount", response.path("skippedCount").asInt(0),
            "failedCount", response.path("failedCount").asInt(0)
        );
    }

    @Transactional(readOnly = true)
    public List<PendingRosterChange> getUnmatchedCompetitors(UUID orgId, UUID tournamentId) {
        tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tournament not found"));
        return pendingRosterChangeRepository
            .findByTournamentIdAndChangeTypeAndStatusOrderByCreatedAtUtcDesc(tournamentId, "UNMATCHED_COMPETITOR", "PENDING");
    }

    @Transactional
    public PendingRosterChange resolvePendingRosterChange(
        UUID orgId,
        UUID changeId,
        UUID actorUserId,
        UUID targetDivisionRunId,
        UUID targetDivisionId,
        String action,
        String notes
    ) {
        PendingRosterChange change = pendingRosterChangeRepository.findByIdAndOrgId(changeId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Pending roster change not found"));

        if (!"DISMISS".equalsIgnoreCase(action) && change.getPersonId() != null) {
            Person person = personRepository.findByIdAndOrgId(change.getPersonId(), orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Person not found"));

            DivisionRun targetRun = null;
            if (targetDivisionRunId != null) {
                targetRun = divisionRunRepository.findByIdAndOrgId(targetDivisionRunId, orgId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Target division run not found"));
            } else if (targetDivisionId != null) {
                Division div = divisionRepository.findByIdAndOrgId(targetDivisionId, orgId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Target division not found"));
                List<DivisionRun> runs = divisionRunRepository.findByDivisionIdAndOrgIdAndIsActiveTrue(div.getId(), orgId);
                if (!runs.isEmpty()) {
                    targetRun = runs.getFirst();
                } else {
                    String divName = div.getDisplayName() != null ? div.getDisplayName() : div.getName();
                    targetRun = divisionRunRepository.save(DivisionRun.builder()
                        .orgId(orgId)
                        .tournamentId(change.getTournamentId())
                        .divisionId(div.getId())
                        .name(divName)
                        .displayName(divName)
                        .status("QUEUED")
                        .isActive(true)
                        .build());
                }
            }

            if (targetRun != null) {
                ensureCompetitorEntry(orgId, targetRun.getId(), person);
                if ("QUEUED".equalsIgnoreCase(targetRun.getStatus())) {
                    bracketService.autoReseedForLiveRegistration(
                        orgId, targetRun.getId(), change.getSourceSubmissionId(),
                        "Admin resolved pending roster change");
                }
            }
        }

        change.setStatus("DISMISS".equalsIgnoreCase(action) ? "DISMISSED" : "RESOLVED");
        change.setResolutionNotes(notes);
        change.setResolvedAtUtc(Instant.now());
        change.setResolvedBy(actorUserId);
        PendingRosterChange saved = pendingRosterChangeRepository.save(change);
        UUID divExtId = targetDivisionId != null ? targetDivisionId
            : (targetDivisionRunId != null ? targetDivisionRunId : saved.getDivisionRunId());
        if (divExtId == null) {
            divExtId = saved.getTournamentId();
        }
        trackerEventClient.emitDivisionHop(
            orgId, saved.getTournamentId(), divExtId, "ROSTER_CHANGE_RESOLVED", "ADVANCE", saved.getStatus(),
            actorUserId != null ? actorUserId.toString() : null, "USER", List.of("ADMIN"),
            saved.getStatus(), "Pending roster change resolved",
            "resolve:" + saved.getId() + ":" + saved.getStatus(),
            null, Map.of("changeId", saved.getId().toString(), "changeType", saved.getChangeType(), "status", saved.getStatus())
        );
        return saved;
    }

    private List<Tournament> resolveTargetTournaments(IntakeSyncRequest req) {
        if (req.tournamentId() != null) {
            return tournamentRepository.findByIdAndOrgId(req.tournamentId(), req.orgId())
                .map(List::of).orElse(List.of());
        }
        if (req.formId() != null) {
            List<Tournament> byForm = tournamentRepository.findByOrgIdAndSourceFormId(req.orgId(), req.formId());
            if (!byForm.isEmpty()) return byForm;
        }
        UUID opUuid = parseUuid(req.operationId());
        if (opUuid != null) {
            return tournamentRepository.findByOrgIdAndOperationId(req.orgId(), opUuid);
        }
        return List.of();
    }

    private Person upsertPersonAndSchool(IntakeSyncRequest req) {
        School school = null;
        if (req.schoolName() != null && !req.schoolName().isBlank()) {
            String trimmedSchool = req.schoolName().trim();
            school = schoolRepository.findByOrgIdAndNameIgnoreCase(req.orgId(), trimmedSchool)
                .orElseGet(() -> School.builder()
                    .orgId(req.orgId())
                    .name(trimmedSchool)
                    .displayName(trimmedSchool)
                    .build());
            if (req.city() != null && !req.city().isBlank()) school.setCity(req.city().trim());
            if (req.state() != null && !req.state().isBlank()) school.setState(req.state().trim());
            school.setUpdatedAtUtc(Instant.now());
            school = schoolRepository.save(school);
        }

        Person person = personRepository.findBySourceSubmissionIdAndOrgId(req.submissionId(), req.orgId())
            .orElseGet(() -> Person.builder()
                .orgId(req.orgId())
                .sourceSubmissionId(req.submissionId())
                .build());

        person.setFirstName(req.firstName() != null && !req.firstName().isBlank() ? req.firstName().trim() : "Competitor");
        person.setLastName(req.lastName() != null ? req.lastName().trim() : "");
        if (req.email() != null) person.setEmail(req.email());
        if (req.dateOfBirth() != null && !req.dateOfBirth().isBlank()) {
            try {
                person.setDateOfBirth(LocalDate.parse(req.dateOfBirth().trim()));
            } catch (Exception ignored) {
            }
        }
        if (req.weight() != null) person.setWeight(req.weight());
        if (req.height() != null) person.setHeight(req.height());
        if (req.membershipId() != null) person.setMembershipId(req.membershipId());
        if (school != null) person.setSchoolId(school.getId());
        if (req.city() != null && !req.city().isBlank()) person.setCity(req.city().trim());
        if (req.state() != null && !req.state().isBlank()) person.setState(req.state().trim());

        if (req.rankName() != null && !req.rankName().isBlank()) {
            rankRepository.findByOrgIdAndDisplayTextIgnoreCase(req.orgId(), req.rankName().trim())
                .ifPresent(r -> person.setRankId(r.getId()));
        }
        if (req.gender() != null && !req.gender().isBlank()) {
            String g = req.gender().trim();
            collectionItemRepository.findByOrgIdAndIsActiveTrue(req.orgId()).stream()
                .filter(ci -> g.equalsIgnoreCase(ci.getDisplayText()) || g.equalsIgnoreCase(ci.getValueText()))
                .findFirst()
                .ifPresent(ci -> person.setGenderItemId(ci.getId()));
        }

        ObjectNode attrs = req.customAttributes() != null && req.customAttributes().isObject()
            ? (ObjectNode) req.customAttributes().deepCopy()
            : objectMapper.createObjectNode();
        if (req.gender() != null && !req.gender().isBlank()) attrs.put("gender", req.gender().trim());
        if (req.rankName() != null && !req.rankName().isBlank()) attrs.put("rank", req.rankName().trim());
        person.setCustomAttributesJson(attrs);
        person.setUpdatedAtUtc(Instant.now());

        return personRepository.save(person);
    }

    private TournamentModule resolveOrCreateModule(UUID orgId, Tournament tournament, UUID formId, SelectionItem sel) {
        String jobRef = sel.externalJobRef();
        if (jobRef != null && !jobRef.isBlank()) {
            Optional<TournamentModule> byRef = moduleRepository
                .findByTournamentIdAndOrgIdAndSourceIntakeJobId(tournament.getId(), orgId, jobRef);
            if (byRef.isPresent()) {
                return byRef.get();
            }
        }
        String title = sel.jobTitle() != null && !sel.jobTitle().isBlank()
            ? sel.jobTitle().trim()
            : (sel.optionLabel() != null && !sel.optionLabel().isBlank() ? sel.optionLabel().trim() : "Event");

        return moduleRepository.findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(tournament.getId(), orgId, title)
            .orElseGet(() -> moduleRepository.save(TournamentModule.builder()
                .orgId(orgId)
                .tournamentId(tournament.getId())
                .sourceFormId(formId)
                .sourceIntakeJobId(jobRef)
                .name(title)
                .displayName(title)
                .bracketType("SINGLE_ELIMINATION")
                .isActive(true)
                .build()));
    }

    private void upsertModuleCompetitor(UUID orgId, UUID moduleId, UUID personId) {
        ModuleCompetitor mc = moduleCompetitorRepository.findByModuleIdAndPersonIdAndOrgId(moduleId, personId, orgId)
            .orElseGet(() -> ModuleCompetitor.builder()
                .orgId(orgId)
                .moduleId(moduleId)
                .personId(personId)
                .build());
        mc.setActive(true);
        moduleCompetitorRepository.save(mc);
    }

    private List<Division> findMatchingDivisions(UUID orgId, Tournament tournament, TournamentModule module, Person person) {
        List<Division> divisions = divisionRepository.findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(module.getId(), orgId);
        if (divisions.isEmpty()) {
            return List.of();
        }
        LocalDate cutoffDate = divisionService.resolveAgeCutoffDate(tournament);
        Map<UUID, String> genderLabels = collectionItemRepository.findByOrgIdAndIsActiveTrue(orgId).stream()
            .collect(Collectors.toMap(TournamentCollectionItem::getId,
                ci -> ci.getDisplayText() != null ? ci.getDisplayText() : ci.getValueText(), (a, b) -> a));
        Map<UUID, String> rankLabels = rankRepository.findByOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(orgId).stream()
            .collect(Collectors.toMap(Rank::getId,
                r -> r.getDisplayText() != null ? r.getDisplayText() : r.getValueText(), (a, b) -> a));

        List<Division> matched = new ArrayList<>();
        for (Division div : divisions) {
            Set<UUID> allowedRankIds = div.getRankGroupId() == null ? Set.of() :
                rankGroupRankRepository.findByRankGroupIdAndOrgIdAndIsActiveTrue(div.getRankGroupId(), orgId)
                    .stream().map(RankGroupRank::getRankId).collect(Collectors.toSet());
            if (divisionService.matchesDivision(person, div, allowedRankIds, genderLabels, rankLabels, cutoffDate)) {
                matched.add(div);
            }
        }
        return matched;
    }

    private void ensureCompetitorEntry(UUID orgId, UUID divisionRunId, Person person) {
        List<CompetitorEntry> existing = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        boolean alreadyIn = existing.stream().anyMatch(ce -> Objects.equals(ce.getPersonId(), person.getId()));
        if (alreadyIn) {
            return;
        }
        String fullName = (person.getFirstName() + " " + person.getLastName()).trim();
        String publicName = PublicNameFormatter.toPublicDisplayName(person.getFirstName(), person.getLastName());
        competitorEntryRepository.save(CompetitorEntry.builder()
            .orgId(orgId)
            .divisionRunId(divisionRunId)
            .personId(person.getId())
            .sourceSubmissionId(person.getSourceSubmissionId())
            .displayName(fullName)
            .publicDisplayName(publicName)
            .city(person.getCity())
            .state(person.getState())
            .seed(existing.size() + 1)
            .status("CHECKED_IN")
            .build());
    }

    private int handleCancellation(UUID orgId, Tournament tournament, Person person, UUID submissionId) {
        int affected = 0;
        for (ModuleCompetitor mc : moduleCompetitorRepository.findByPersonIdAndOrgIdAndIsActiveTrue(person.getId(), orgId)) {
            mc.setActive(false);
            moduleCompetitorRepository.save(mc);
        }
        List<CompetitorEntry> entries = competitorEntryRepository.findBySourceSubmissionId(submissionId);
        for (CompetitorEntry entry : entries) {
            DivisionRun run = divisionRunRepository.findByIdAndOrgId(entry.getDivisionRunId(), orgId).orElse(null);
            if (run == null || !run.getTournamentId().equals(tournament.getId()) || !run.isActive()) {
                continue;
            }
            if ("QUEUED".equalsIgnoreCase(run.getStatus())) {
                competitorEntryRepository.delete(entry);
                bracketService.autoReseedForLiveRegistration(
                    orgId, run.getId(), submissionId,
                    "Competitor cancelled registration");
                affected++;
            } else {
                pendingRosterChangeRepository.save(PendingRosterChange.builder()
                    .orgId(orgId)
                    .tournamentId(tournament.getId())
                    .divisionRunId(run.getId())
                    .personId(person.getId())
                    .sourceSubmissionId(submissionId)
                    .changeType("SCRATCH_REQUEST")
                    .status("PENDING")
                    .payloadJson(objectMapper.valueToTree(Map.of(
                        "personId", person.getId().toString(),
                        "displayName", entry.getDisplayName(),
                        "divisionRunId", run.getId().toString(),
                        "divisionStatus", run.getStatus()
                    )))
                    .build());
                affected++;
            }
        }
        return affected;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
