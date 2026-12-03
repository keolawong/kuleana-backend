package com.kahua.tournament.controller;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.CsvImportExportService;
import com.kahua.tournament.service.ReferenceSeedService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
public class RegistrationCheckinController {

    private final PersonRepository personRepository;
    private final PersonRoleRepository personRoleRepository;
    private final TournamentRoleRepository roleRepository;
    private final SchoolRepository schoolRepository;
    private final RankRepository rankRepository;
    private final TournamentModuleRepository moduleRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final ReferenceSeedService referenceSeedService;
    private final CsvImportExportService csvService;

    @GetMapping("/{tournamentId}/athletes")
    public ResponseEntity<List<Map<String, Object>>> getTournamentAthletes(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(buildTournamentPersonSummaries(orgId, tournamentId));
    }

    @GetMapping("/{tournamentId}/registrations")
    public ResponseEntity<List<Map<String, Object>>> getTournamentRegistrations(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(buildTournamentPersonSummaries(orgId, tournamentId));
    }

    @PostMapping("/{tournamentId}/badges-printed")
    @Transactional
    public ResponseEntity<Map<String, Object>> markBadgesPrinted(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, List<UUID>> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        int count = toggleRole(orgId, tournamentId, body.getOrDefault("personIds", List.of()), "BADGE_PRINTED", true);
        return ResponseEntity.ok(Map.of("updated", count));
    }

    @PostMapping("/{tournamentId}/badges-pending")
    @Transactional
    public ResponseEntity<Map<String, Object>> markBadgesPending(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, List<UUID>> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        int count = toggleRole(orgId, tournamentId, body.getOrDefault("personIds", List.of()), "BADGE_PRINTED", false);
        return ResponseEntity.ok(Map.of("updated", count));
    }

    @PostMapping("/{tournamentId}/checked-in")
    @Transactional
    public ResponseEntity<Map<String, Object>> markCheckedIn(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, List<UUID>> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        int count = toggleRole(orgId, tournamentId, body.getOrDefault("personIds", List.of()), "CHECKED_IN", true);
        return ResponseEntity.ok(Map.of("updated", count));
    }

    @PostMapping("/{tournamentId}/checkin-pending")
    @Transactional
    public ResponseEntity<Map<String, Object>> markCheckinPending(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, List<UUID>> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        int count = toggleRole(orgId, tournamentId, body.getOrDefault("personIds", List.of()), "CHECKED_IN", false);
        return ResponseEntity.ok(Map.of("updated", count));
    }

    @GetMapping("/persons/template")
    public ResponseEntity<String> personTemplate() {
        return csvResponse("person_template.csv", CsvImportExportService.personTemplateCsv());
    }

    @PostMapping("/{tournamentId}/persons/upload")
    public ResponseEntity<Map<String, Object>> uploadPersonsCsv(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestParam("file") MultipartFile file,
        Authentication auth
    ) throws IOException {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(csvService.importPersonsCsv(orgId, tournamentId, file.getInputStream()));
    }

    @GetMapping("/divisions/template")
    public ResponseEntity<String> divisionTemplate() {
        return csvResponse("division_template.csv", CsvImportExportService.divisionTemplateCsv());
    }

    @PostMapping("/{tournamentId}/divisions/upload")
    public ResponseEntity<Map<String, Object>> uploadDivisionsCsv(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestParam("file") MultipartFile file,
        Authentication auth
    ) throws IOException {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(csvService.importDivisionsCsv(orgId, tournamentId, file.getInputStream()));
    }

    @GetMapping("/{tournamentId}/schools/export")
    public ResponseEntity<String> exportSchools(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return csvResponse("schools_export.csv", csvService.exportSchoolsCsv(orgId, tournamentId));
    }

    @GetMapping("/{tournamentId}/results/export")
    public ResponseEntity<String> exportResults(
        @PathVariable UUID tournamentId,
        @RequestParam(defaultValue = "false") boolean includeExhibition,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return csvResponse("bracket_results.csv", csvService.exportResultsCsv(orgId, tournamentId, includeExhibition));
    }

    @GetMapping("/results/template")
    public ResponseEntity<String> resultsTemplate() {
        return csvResponse("results_template.csv", CsvImportExportService.resultsTemplateCsv());
    }

    private int toggleRole(UUID orgId, UUID tournamentId, List<UUID> personIds, String roleName, boolean active) {
        referenceSeedService.ensureOrgDefaults(orgId);
        TournamentRole role = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, roleName)
            .orElseThrow(() -> new IllegalStateException("Role missing: " + roleName));
        int updated = 0;
        for (UUID personId : personIds) {
            Optional<PersonRole> existing = personRoleRepository
                .findByPersonIdAndTournamentIdAndRoleIdAndOrgId(personId, tournamentId, role.getId(), orgId);
            if (active) {
                PersonRole pr = existing.orElseGet(() -> PersonRole.builder()
                    .orgId(orgId).personId(personId).tournamentId(tournamentId).roleId(role.getId()).build());
                pr.setActive(true);
                personRoleRepository.save(pr);
                updated++;
            } else if (existing.isPresent()) {
                PersonRole pr = existing.get();
                pr.setActive(false);
                personRoleRepository.save(pr);
                updated++;
            }
        }
        return updated;
    }

    private List<Map<String, Object>> buildTournamentPersonSummaries(UUID orgId, UUID tournamentId) {
        List<TournamentModule> modules = moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId);
        Map<UUID, List<String>> modulesByPerson = new HashMap<>();
        Set<UUID> personIds = new LinkedHashSet<>();

        for (TournamentModule m : modules) {
            String modLabel = m.getDisplayName() != null ? m.getDisplayName() : m.getName();
            for (ModuleCompetitor mc : moduleCompetitorRepository.findByModuleIdAndOrgIdAndIsActiveTrue(m.getId(), orgId)) {
                personIds.add(mc.getPersonId());
                modulesByPerson.computeIfAbsent(mc.getPersonId(), k -> new ArrayList<>()).add(modLabel);
            }
        }

        List<PersonRole> activeRoles = personRoleRepository.findByTournamentIdAndOrgIdAndIsActiveTrue(tournamentId, orgId);
        for (PersonRole pr : activeRoles) {
            personIds.add(pr.getPersonId());
        }
        if (personIds.isEmpty()) {
            return List.of();
        }

        Map<UUID, TournamentRole> roleMap = roleRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(TournamentRole::getId, Function.identity()));
        Map<UUID, Set<String>> rolesByPerson = new HashMap<>();
        for (PersonRole pr : activeRoles) {
            TournamentRole r = roleMap.get(pr.getRoleId());
            if (r != null) {
                rolesByPerson.computeIfAbsent(pr.getPersonId(), k -> new HashSet<>()).add(r.getName().toUpperCase());
            }
        }

        Map<UUID, School> schoolMap = schoolRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(School::getId, Function.identity()));
        Map<UUID, Rank> rankMap = rankRepository.findByOrgIdOrderByDisplayOrderAsc(orgId).stream()
            .collect(Collectors.toMap(Rank::getId, Function.identity()));

        List<DivisionRun> activeBrackets = divisionRunRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId);
        Instant earliestBracket = activeBrackets.stream()
            .map(DivisionRun::getCreatedAtUtc)
            .filter(Objects::nonNull)
            .min(Comparator.naturalOrder())
            .orElse(null);

        Map<UUID, List<String>> bracketsByPerson = new HashMap<>();
        for (DivisionRun b : activeBrackets) {
            String bName = b.getDisplayName() != null ? b.getDisplayName() : b.getName();
            for (CompetitorEntry ce : competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(b.getId())) {
                if (ce.getPersonId() != null) {
                    bracketsByPerson.computeIfAbsent(ce.getPersonId(), k -> new ArrayList<>()).add(bName);
                }
            }
        }

        return personRepository.findByIdInAndOrgId(new ArrayList<>(personIds), orgId).stream()
            .filter(Person::isActive)
            .sorted(Comparator.comparing(Person::getLastName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Person::getFirstName, String.CASE_INSENSITIVE_ORDER))
            .map(p -> {
                Set<String> rSet = rolesByPerson.getOrDefault(p.getId(), Set.of());
                School s = p.getSchoolId() != null ? schoolMap.get(p.getSchoolId()) : null;
                Rank r = p.getRankId() != null ? rankMap.get(p.getRankId()) : null;
                boolean infoChanged = earliestBracket != null
                    && p.getUpdatedAtUtc() != null
                    && p.getUpdatedAtUtc().isAfter(earliestBracket.plusSeconds(2))
                    && (p.getInfoChangedAckAtUtc() == null || p.getUpdatedAtUtc().isAfter(p.getInfoChangedAckAtUtc()));

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("personId", p.getId());
                row.put("firstName", p.getFirstName());
                row.put("lastName", p.getLastName());
                row.put("email", p.getEmail());
                row.put("membershipId", p.getMembershipId());
                row.put("dateOfBirth", p.getDateOfBirth());
                row.put("weight", p.getWeight());
                row.put("height", p.getHeight());
                row.put("schoolId", p.getSchoolId());
                row.put("schoolName", s != null ? (s.getDisplayName() != null ? s.getDisplayName() : s.getName()) : null);
                row.put("rankId", p.getRankId());
                row.put("rankName", r != null ? r.getDisplayText() : null);
                row.put("modules", modulesByPerson.getOrDefault(p.getId(), List.of()));
                row.put("brackets", bracketsByPerson.getOrDefault(p.getId(), List.of()));
                row.put("isCoach", rSet.contains("COACH") && !rSet.contains("ATHLETE"));
                row.put("checkedIn", rSet.contains("CHECKED_IN"));
                row.put("badgePrinted", rSet.contains("BADGE_PRINTED"));
                row.put("infoChanged", infoChanged);
                return row;
            })
            .toList();
    }

    private static ResponseEntity<String> csvResponse(String filename, String content) {
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
            .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
            .body(content);
    }
}
