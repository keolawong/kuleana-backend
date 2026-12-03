package com.kahua.tournament.controller;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.ReferenceSeedService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER')")
public class RosterImportController {

    private final TournamentRepository tournamentRepository;
    private final EventConfigRepository eventConfigRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final PersonRepository personRepository;
    private final SchoolRepository schoolRepository;
    private final RankRepository rankRepository;
    private final TournamentCollectionRepository collectionRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final TournamentModuleRepository moduleRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final TournamentRoleRepository roleRepository;
    private final PersonRoleRepository personRoleRepository;
    private final ReferenceSeedService referenceSeedService;
    private final ObjectMapper objectMapper;

    @Value("${tournament.registration-base-url:http://localhost:8084}")
    private String registrationBaseUrl;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    public record ExternalRosterCompetitor(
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
    public record ExternalRosterDivision(UUID optionId, String label, List<ExternalRosterCompetitor> competitors) {}
    public record ExternalRosterExport(UUID formId, UUID orgId, String title, List<ExternalRosterDivision> divisions) {}

    public record CsvCompetitorRow(String divisionName, String displayName, String clubOrTeam, Integer seed, Integer competitorNumber) {}
    public record CsvImportRequest(List<CsvCompetitorRow> rows) {}

    @PostMapping("/{tournamentId}/import-registration/{formId}")
    @Transactional
    public ResponseEntity<Map<String, Object>> importFromRegistration(
        @PathVariable UUID tournamentId,
        @PathVariable UUID formId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));

        ExternalRosterExport export = RestClient.builder()
            .baseUrl(registrationBaseUrl)
            .build()
            .get()
            .uri("/api/internal/registration/forms/{formId}/roster", formId)
            .header("X-Internal-Api-Key", internalApiKey)
            .retrieve()
            .body(ExternalRosterExport.class);

        if (export == null || export.divisions() == null) {
            return ResponseEntity.ok(Map.of("divisionsCreated", 0, "competitorsImported", 0));
        }

        referenceSeedService.ensureOrgDefaults(orgId);
        TournamentCollection genderCol = collectionRepository.findByOrgIdAndNameAndTournamentIdIsNull(orgId, "gender").orElse(null);
        TournamentRole athleteRole = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "ATHLETE").orElse(null);

        EventConfig defaultConfig = getOrCreateDefaultConfig(orgId);
        int divCount = 0;
        int compCount = 0;
        int seq = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId).size();

        for (ExternalRosterDivision extDiv : export.divisions()) {
            TournamentModule mod = moduleRepository
                .findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(tournamentId, orgId, extDiv.label())
                .orElseGet(() -> moduleRepository.save(TournamentModule.builder()
                    .orgId(orgId).tournamentId(tournamentId).eventConfigId(defaultConfig.getId())
                    .name(extDiv.label()).displayName(extDiv.label()).build()));

            DivisionRun run = divisionRunRepository.save(DivisionRun.builder()
                .orgId(orgId)
                .tournamentId(tournamentId)
                .eventConfigId(defaultConfig.getId())
                .sourceFormId(formId)
                .sourceOptionId(extDiv.optionId())
                .name(extDiv.label())
                .displayName(extDiv.label())
                .status("QUEUED")
                .sequenceOrder(seq++)
                .build());
            divCount++;

            int seed = 1;
            if (extDiv.competitors() != null) {
                for (ExternalRosterCompetitor c : extDiv.competitors()) {
                    Person person = upsertPersonFromExport(orgId, tournamentId, c, genderCol, athleteRole);
                    moduleCompetitorRepository.findByModuleIdAndPersonIdAndOrgId(mod.getId(), person.getId(), orgId)
                        .orElseGet(() -> moduleCompetitorRepository.save(ModuleCompetitor.builder()
                            .orgId(orgId).moduleId(mod.getId()).personId(person.getId()).build()));

                    competitorEntryRepository.save(CompetitorEntry.builder()
                        .orgId(orgId)
                        .divisionRunId(run.getId())
                        .personId(person.getId())
                        .sourceSubmissionId(c.submissionId())
                        .displayName(c.displayName())
                        .publicDisplayName(c.publicDisplayName() != null ? c.publicDisplayName() : toPublicName(c.displayName()))
                        .clubOrTeam(c.clubOrTeam())
                        .seed(seed++)
                        .status("CHECKED_IN")
                        .build());
                    compCount++;
                }
            }
        }

        return ResponseEntity.ok(Map.of("divisionsCreated", divCount, "competitorsImported", compCount));
    }

    private Person upsertPersonFromExport(
        UUID orgId,
        UUID tournamentId,
        ExternalRosterCompetitor c,
        TournamentCollection genderCol,
        TournamentRole athleteRole
    ) {
        String schoolName = c.schoolName() != null && !c.schoolName().isBlank() ? c.schoolName().trim() : c.clubOrTeam();
        UUID schoolId = (schoolName == null || schoolName.isBlank()) ? null : schoolRepository
            .findByOrgIdAndNameIgnoreCase(orgId, schoolName)
            .orElseGet(() -> schoolRepository.save(School.builder()
                .orgId(orgId).name(schoolName).displayName(schoolName).build()))
            .getId();

        UUID rankId = (c.rankName() == null || c.rankName().isBlank()) ? null : rankRepository
            .findByOrgIdAndDisplayTextIgnoreCase(orgId, c.rankName().trim())
            .orElseGet(() -> rankRepository.save(Rank.builder()
                .orgId(orgId).displayText(c.rankName().trim()).valueText(c.rankName().trim()).displayOrder(99).build()))
            .getId();

        UUID genderId = (genderCol == null || c.gender() == null || c.gender().isBlank()) ? null : collectionItemRepository
            .findByCollectionIdAndOrgIdAndDisplayTextIgnoreCase(genderCol.getId(), orgId, c.gender().trim())
            .map(TournamentCollectionItem::getId)
            .orElse(null);

        String[] split = c.displayName() != null ? c.displayName().trim().split("\\s+", 2) : new String[]{"Competitor", ""};
        String first = (c.firstName() != null && !c.firstName().isBlank()) ? c.firstName().trim() : split[0];
        String last = (c.lastName() != null && !c.lastName().isBlank()) ? c.lastName().trim() : (split.length > 1 ? split[1] : "Athlete");
        LocalDate dob = null;
        if (c.dateOfBirth() != null && !c.dateOfBirth().isBlank()) {
            try { dob = LocalDate.parse(c.dateOfBirth().trim()); } catch (Exception ignored) {}
        }

        Person person = c.submissionId() != null
            ? personRepository.findBySourceSubmissionIdAndOrgId(c.submissionId(), orgId).orElseGet(Person::new)
            : new Person();
        person.setOrgId(orgId);
        person.setSourceSubmissionId(c.submissionId());
        person.setFirstName(first);
        person.setLastName(last);
        if (c.email() != null) person.setEmail(c.email());
        if (dob != null) person.setDateOfBirth(dob);
        if (c.weight() != null) person.setWeight(c.weight());
        if (c.height() != null) person.setHeight(c.height());
        if (c.membershipId() != null) person.setMembershipId(c.membershipId());
        if (schoolId != null) person.setSchoolId(schoolId);
        if (rankId != null) person.setRankId(rankId);
        if (genderId != null) person.setGenderItemId(genderId);
        person.setUpdatedAtUtc(java.time.Instant.now());
        Person saved = personRepository.save(person);

        if (athleteRole != null) {
            personRoleRepository.findByPersonIdAndTournamentIdAndRoleIdAndOrgId(saved.getId(), tournamentId, athleteRole.getId(), orgId)
                .orElseGet(() -> personRoleRepository.save(PersonRole.builder()
                    .orgId(orgId).personId(saved.getId()).tournamentId(tournamentId).roleId(athleteRole.getId()).build()));
        }
        return saved;
    }

    @PostMapping("/{tournamentId}/import-csv")
    @Transactional
    public ResponseEntity<Map<String, Object>> importFromCsv(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody CsvImportRequest request,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));

        if (request == null || request.rows() == null || request.rows().isEmpty()) {
            return ResponseEntity.ok(Map.of("divisionsCreated", 0, "competitorsImported", 0));
        }

        EventConfig defaultConfig = getOrCreateDefaultConfig(orgId);
        Map<String, List<CsvCompetitorRow>> byDivision = new LinkedHashMap<>();
        for (CsvCompetitorRow row : request.rows()) {
            String div = (row.divisionName() == null || row.divisionName().isBlank()) ? "General Division" : row.divisionName().trim();
            byDivision.computeIfAbsent(div, k -> new ArrayList<>()).add(row);
        }

        int divCount = 0;
        int compCount = 0;
        int seq = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId).size();

        for (Map.Entry<String, List<CsvCompetitorRow>> entry : byDivision.entrySet()) {
            DivisionRun run = divisionRunRepository.save(DivisionRun.builder()
                .orgId(orgId)
                .tournamentId(tournamentId)
                .eventConfigId(defaultConfig.getId())
                .name(entry.getKey())
                .status("QUEUED")
                .sequenceOrder(seq++)
                .build());
            divCount++;

            int seedFallback = 1;
            for (CsvCompetitorRow row : entry.getValue()) {
                String name = row.displayName() != null ? row.displayName().trim() : "Competitor";
                competitorEntryRepository.save(CompetitorEntry.builder()
                    .orgId(orgId)
                    .divisionRunId(run.getId())
                    .competitorNumber(row.competitorNumber())
                    .displayName(name)
                    .publicDisplayName(toPublicName(name))
                    .clubOrTeam(row.clubOrTeam())
                    .seed(row.seed() != null ? row.seed() : seedFallback++)
                    .status("CHECKED_IN")
                    .build());
                compCount++;
            }
        }

        return ResponseEntity.ok(Map.of("divisionsCreated", divCount, "competitorsImported", compCount));
    }

    private EventConfig getOrCreateDefaultConfig(UUID orgId) {
        return eventConfigRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .findFirst()
            .orElseGet(() -> eventConfigRepository.save(EventConfig.builder()
                .orgId(orgId)
                .code("DEFAULT_SPARRING")
                .name("Standard Match")
                .scoringEngineType("SINGLE_ELIMINATION")
                .scoreboardTemplate("SPARRING_MATCH")
                .rulesJson(objectMapper.valueToTree(Map.of("type", "SPARRING", "rounds", 2, "roundDurationSec", 120)))
                .build()));
    }

    private String toPublicName(String fullName) {
        if (fullName == null || fullName.isBlank()) return "Competitor";
        String[] parts = fullName.trim().split("\\s+");
        if (parts.length == 1) return parts[0];
        return parts[0] + " " + Character.toUpperCase(parts[parts.length - 1].charAt(0)) + ".";
    }
}
