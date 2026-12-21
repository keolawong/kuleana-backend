package com.kahua.tournament.controller;

import com.kahua.tournament.entity.ModuleCompetitor;
import com.kahua.tournament.entity.Person;
import com.kahua.tournament.entity.PersonRole;
import com.kahua.tournament.repository.ModuleCompetitorRepository;
import com.kahua.tournament.repository.PersonRepository;
import com.kahua.tournament.repository.PersonRoleRepository;
import com.kahua.tournament.repository.TournamentModuleRepository;
import com.kahua.tournament.service.DivisionAssignmentService;
import com.kahua.tournament.service.PersonQueryService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER', 'OPERATOR')")
public class PersonController {

    private final PersonRepository personRepository;
    private final PersonRoleRepository personRoleRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final TournamentModuleRepository moduleRepository;
    private final DivisionAssignmentService divisionAssignmentService;
    private final PersonQueryService personQueryService;

    @GetMapping("/persons")
    public ResponseEntity<?> listPersons(
        @RequestParam(value = "tournamentId", required = false) UUID tournamentId,
        @RequestParam(value = "page", required = false) Integer page,
        @RequestParam(value = "size", required = false) Integer size,
        @RequestParam(value = "q", required = false) String q,
        @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        if (page != null || size != null) {
            int p = Math.max(0, page != null ? page : 0);
            int s = Math.min(200, Math.max(1, size != null ? size : 50));
            var res = personQueryService.listPersonsPage(orgId, tournamentId, q, p, s);
            if (ifNoneMatch != null && ifNoneMatch.equals(res.etag())) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(res.etag()).build();
            }
            return ResponseEntity.ok().eTag(res.etag()).body(res.payload());
        }
        var res = personQueryService.listPersonsAll(orgId, tournamentId, q);
        if (ifNoneMatch != null && ifNoneMatch.equals(res.etag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(res.etag()).build();
        }
        return ResponseEntity.ok().eTag(res.etag()).body(res.payload());
    }

    @GetMapping("/persons/search")
    public ResponseEntity<List<Map<String, Object>>> searchPersons(
        @RequestParam("q") String query,
        @RequestParam(value = "tournamentId", required = false) UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(personQueryService.listPersonsAll(orgId, tournamentId, query).payload());
    }

    @GetMapping("/persons/{personId}")
    public ResponseEntity<Map<String, Object>> getPerson(
        @PathVariable UUID personId,
        @RequestParam(value = "tournamentId", required = false) UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(personQueryService.getPerson(orgId, tournamentId, personId));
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
        Person saved = personRepository.save(person);
        divisionAssignmentService.reevaluateNonOverriddenForPerson(orgId, saved.getId(), resolveActorId(auth));
        return ResponseEntity.ok(saved);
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
        ModuleCompetitor saved = moduleCompetitorRepository.findByModuleIdAndPersonIdAndOrgId(moduleId, personId, orgId)
            .map(existing -> {
                existing.setActive(true);
                return moduleCompetitorRepository.save(existing);
            })
            .orElseGet(() -> moduleCompetitorRepository.save(ModuleCompetitor.builder()
                .orgId(orgId)
                .moduleId(moduleId)
                .personId(personId)
                .build()));
        moduleRepository.findByIdAndOrgId(moduleId, orgId).ifPresent(module ->
            divisionAssignmentService.evaluateAndUpsertForPersonInModule(
                orgId, module.getTournamentId(), moduleId, personId, resolveActorId(auth))
        );
        return ResponseEntity.ok(saved);
    }

    private static UUID resolveActorId(Authentication auth) {
        if (auth == null || auth.getName() == null) return null;
        try {
            return UUID.fromString(auth.getName());
        } catch (IllegalArgumentException e) {
            return null;
        }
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
