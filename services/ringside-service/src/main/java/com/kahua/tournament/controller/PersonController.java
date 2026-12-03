package com.kahua.tournament.controller;

import com.kahua.tournament.entity.ModuleCompetitor;
import com.kahua.tournament.entity.Person;
import com.kahua.tournament.entity.PersonRole;
import com.kahua.tournament.entity.Rank;
import com.kahua.tournament.entity.School;
import com.kahua.tournament.entity.TournamentCollectionItem;
import com.kahua.tournament.entity.TournamentModule;
import com.kahua.tournament.repository.ModuleCompetitorRepository;
import com.kahua.tournament.repository.PersonRepository;
import com.kahua.tournament.repository.PersonRoleRepository;
import com.kahua.tournament.repository.RankRepository;
import com.kahua.tournament.repository.SchoolRepository;
import com.kahua.tournament.repository.TournamentCollectionItemRepository;
import com.kahua.tournament.repository.TournamentModuleRepository;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
public class PersonController {

    private final PersonRepository personRepository;
    private final PersonRoleRepository personRoleRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final TournamentModuleRepository moduleRepository;
    private final SchoolRepository schoolRepository;
    private final RankRepository rankRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;

    @GetMapping("/persons")
    public ResponseEntity<?> listPersons(
        @RequestParam(value = "tournamentId", required = false) UUID tournamentId,
        @RequestParam(value = "page", required = false) Integer page,
        @RequestParam(value = "size", required = false) Integer size,
        @RequestParam(value = "q", required = false) String q,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        String trimmedQ = q == null ? "" : q.trim();
        if (page != null || size != null) {
            int p = Math.max(0, page != null ? page : 0);
            int s = Math.min(200, Math.max(1, size != null ? size : 50));
            PageRequest pageable = PageRequest.of(p, s);
            Page<Person> personPage = trimmedQ.isEmpty()
                ? personRepository.findByOrgIdAndIsActiveTrueOrderByLastNameAscFirstNameAsc(orgId, pageable)
                : personRepository.searchActiveByOrgId(orgId, trimmedQ, pageable);
            return ResponseEntity.ok(Map.of(
                "items", enrichPersons(orgId, tournamentId, personPage.getContent()),
                "page", personPage.getNumber(),
                "size", personPage.getSize(),
                "totalElements", personPage.getTotalElements(),
                "totalPages", personPage.getTotalPages()
            ));
        }
        List<Person> persons = trimmedQ.isEmpty()
            ? personRepository.findByOrgIdAndIsActiveTrueOrderByLastNameAscFirstNameAsc(orgId)
            : personRepository.searchActiveByOrgId(orgId, trimmedQ);
        return ResponseEntity.ok(enrichPersons(orgId, tournamentId, persons));
    }

    @GetMapping("/persons/search")
    public ResponseEntity<List<Map<String, Object>>> searchPersons(
        @RequestParam("q") String query,
        @RequestParam(value = "tournamentId", required = false) UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        List<Person> persons = personRepository.searchActiveByOrgId(orgId, query == null ? "" : query.trim());
        return ResponseEntity.ok(enrichPersons(orgId, tournamentId, persons));
    }

    @GetMapping("/persons/{personId}")
    public ResponseEntity<Map<String, Object>> getPerson(
        @PathVariable UUID personId,
        @RequestParam(value = "tournamentId", required = false) UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Person person = personRepository.findByIdAndOrgId(personId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Person not found"));
        return ResponseEntity.ok(enrichPersons(orgId, tournamentId, List.of(person)).get(0));
    }

    private List<Map<String, Object>> enrichPersons(UUID orgId, UUID tournamentId, List<Person> persons) {
        if (persons.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> schoolNames = schoolRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(
                School::getId,
                s -> s.getDisplayName() != null && !s.getDisplayName().isBlank() ? s.getDisplayName() : s.getName(),
                (a, b) -> a
            ));
        Map<UUID, String> rankNames = rankRepository.findByOrgIdOrderByDisplayOrderAsc(orgId).stream()
            .collect(Collectors.toMap(Rank::getId, Rank::getDisplayText, (a, b) -> a));
        Map<UUID, String> genderNames = collectionItemRepository.findByOrgIdAndIsActiveTrue(orgId).stream()
            .collect(Collectors.toMap(TournamentCollectionItem::getId, TournamentCollectionItem::getDisplayText, (a, b) -> a));

        List<TournamentModule> modules = tournamentId != null
            ? moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId)
            : moduleRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId);
        Map<UUID, TournamentModule> moduleMap = modules.stream()
            .collect(Collectors.toMap(TournamentModule::getId, m -> m, (a, b) -> a));

        Map<UUID, List<Map<String, Object>>> personEvents = new LinkedHashMap<>();
        for (ModuleCompetitor mc : moduleCompetitorRepository.findByOrgIdAndIsActiveTrue(orgId)) {
            TournamentModule mod = moduleMap.get(mc.getModuleId());
            if (mod == null) continue;
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("id", mod.getId());
            ev.put("name", mod.getName());
            ev.put("displayName", mod.getDisplayName() != null ? mod.getDisplayName() : mod.getName());
            ev.put("tournamentId", mod.getTournamentId());
            personEvents.computeIfAbsent(mc.getPersonId(), k -> new ArrayList<>()).add(ev);
        }

        List<Map<String, Object>> enriched = new ArrayList<>(persons.size());
        for (Person p : persons) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", p.getId());
            row.put("orgId", p.getOrgId());
            row.put("sourceSubmissionId", p.getSourceSubmissionId());
            row.put("schoolId", p.getSchoolId());
            row.put("schoolName", p.getSchoolId() != null ? schoolNames.get(p.getSchoolId()) : null);
            row.put("rankId", p.getRankId());
            row.put("rankName", p.getRankId() != null ? rankNames.get(p.getRankId()) : null);
            row.put("genderItemId", p.getGenderItemId());
            row.put("genderName", p.getGenderItemId() != null ? genderNames.get(p.getGenderItemId()) : null);
            row.put("firstName", p.getFirstName());
            row.put("lastName", p.getLastName());
            row.put("email", p.getEmail());
            row.put("dateOfBirth", p.getDateOfBirth());
            row.put("weight", p.getWeight());
            row.put("height", p.getHeight());
            row.put("membershipId", p.getMembershipId());
            row.put("isActive", p.isActive());
            row.put("infoChangedAckAtUtc", p.getInfoChangedAckAtUtc());
            row.put("createdAtUtc", p.getCreatedAtUtc());
            row.put("updatedAtUtc", p.getUpdatedAtUtc());
            row.put("events", personEvents.getOrDefault(p.getId(), List.of()));
            enriched.add(row);
        }
        return enriched;
    }

    @PostMapping("/persons")
    public ResponseEntity<Person> createPerson(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Person person = Person.builder()
            .orgId(orgId)
            .firstName((String) body.get("firstName"))
            .lastName((String) body.get("lastName"))
            .email((String) body.get("email"))
            .membershipId((String) body.get("membershipId"))
            .dateOfBirth(parseLocalDate(body.get("dateOfBirth")))
            .weight(parseDouble(body.get("weight")))
            .height(parseDouble(body.get("height")))
            .schoolId(parseUuid(body.get("schoolId")))
            .rankId(parseUuid(body.get("rankId")))
            .genderItemId(parseUuid(body.get("genderItemId")))
            .sourceSubmissionId(parseUuid(body.get("sourceSubmissionId")))
            .build();
        return ResponseEntity.ok(personRepository.save(person));
    }

    @PutMapping("/persons/{personId}")
    public ResponseEntity<Person> updatePerson(
        @PathVariable UUID personId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Person person = personRepository.findByIdAndOrgId(personId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Person not found"));
        if (body.containsKey("firstName")) person.setFirstName((String) body.get("firstName"));
        if (body.containsKey("lastName")) person.setLastName((String) body.get("lastName"));
        if (body.containsKey("email")) person.setEmail((String) body.get("email"));
        if (body.containsKey("membershipId")) person.setMembershipId((String) body.get("membershipId"));
        if (body.containsKey("dateOfBirth")) person.setDateOfBirth(parseLocalDate(body.get("dateOfBirth")));
        if (body.containsKey("weight")) person.setWeight(parseDouble(body.get("weight")));
        if (body.containsKey("height")) person.setHeight(parseDouble(body.get("height")));
        if (body.containsKey("schoolId")) person.setSchoolId(parseUuid(body.get("schoolId")));
        if (body.containsKey("rankId")) person.setRankId(parseUuid(body.get("rankId")));
        if (body.containsKey("genderItemId")) person.setGenderItemId(parseUuid(body.get("genderItemId")));
        if (body.containsKey("isActive")) person.setActive(Boolean.TRUE.equals(body.get("isActive")));
        person.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(personRepository.save(person));
    }

    @PostMapping("/persons/{personId}/clear-change-flag")
    public ResponseEntity<Person> clearChangeFlag(
        @PathVariable UUID personId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Person person = personRepository.findByIdAndOrgId(personId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Person not found"));
        person.setInfoChangedAckAtUtc(Instant.now());
        return ResponseEntity.ok(personRepository.save(person));
    }

    @GetMapping("/{tournamentId}/person-roles")
    public ResponseEntity<List<PersonRole>> listPersonRoles(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(personRoleRepository.findByTournamentIdAndOrgIdAndIsActiveTrue(tournamentId, orgId));
    }

    @PostMapping("/{tournamentId}/person-roles")
    public ResponseEntity<PersonRole> assignPersonRole(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID personId = UUID.fromString(String.valueOf(body.get("personId")));
        UUID roleId = UUID.fromString(String.valueOf(body.get("roleId")));
        return ResponseEntity.ok(personRoleRepository
            .findByPersonIdAndTournamentIdAndRoleIdAndOrgId(personId, tournamentId, roleId, orgId)
            .map(existing -> {
                existing.setActive(true);
                return personRoleRepository.save(existing);
            })
            .orElseGet(() -> personRoleRepository.save(PersonRole.builder()
                .orgId(orgId)
                .personId(personId)
                .tournamentId(tournamentId)
                .roleId(roleId)
                .build())));
    }

    @GetMapping("/modules/{moduleId}/competitors")
    public ResponseEntity<List<ModuleCompetitor>> listModuleCompetitors(
        @PathVariable UUID moduleId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(moduleCompetitorRepository.findByModuleIdAndOrgIdAndIsActiveTrue(moduleId, orgId));
    }

    @PostMapping("/modules/{moduleId}/competitors")
    public ResponseEntity<ModuleCompetitor> addModuleCompetitor(
        @PathVariable UUID moduleId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID personId = UUID.fromString(String.valueOf(body.get("personId")));
        return ResponseEntity.ok(moduleCompetitorRepository.findByModuleIdAndPersonIdAndOrgId(moduleId, personId, orgId)
            .map(existing -> {
                existing.setActive(true);
                return moduleCompetitorRepository.save(existing);
            })
            .orElseGet(() -> moduleCompetitorRepository.save(ModuleCompetitor.builder()
                .orgId(orgId)
                .moduleId(moduleId)
                .personId(personId)
                .build())));
    }

    private static UUID parseUuid(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return UUID.fromString(String.valueOf(v));
    }

    private static LocalDate parseLocalDate(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return LocalDate.parse(String.valueOf(v));
    }

    private static Double parseDouble(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return v instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(v));
    }
}
