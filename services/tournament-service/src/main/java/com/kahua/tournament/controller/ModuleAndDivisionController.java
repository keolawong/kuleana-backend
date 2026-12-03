package com.kahua.tournament.controller;

import com.kahua.tournament.entity.Division;
import com.kahua.tournament.entity.Person;
import com.kahua.tournament.entity.TournamentModule;
import com.kahua.tournament.repository.DivisionRepository;
import com.kahua.tournament.repository.TournamentModuleRepository;
import com.kahua.tournament.service.DivisionService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER')")
public class ModuleAndDivisionController {

    private final TournamentModuleRepository moduleRepository;
    private final DivisionRepository divisionRepository;
    private final DivisionService divisionService;

    @GetMapping("/{tournamentId}/modules")
    public ResponseEntity<List<TournamentModule>> listModules(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(moduleRepository.findByTournamentIdAndOrgIdOrderByNameAsc(tournamentId, orgId));
    }

    @PostMapping("/{tournamentId}/modules")
    public ResponseEntity<TournamentModule> createModule(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        String name = (String) body.get("name");
        return ResponseEntity.ok(moduleRepository.save(TournamentModule.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .eventConfigId(parseUuid(body.get("eventConfigId")))
            .collectionItemId(parseUuid(body.get("collectionItemId")))
            .name(name)
            .displayName((String) body.getOrDefault("displayName", name))
            .bracketType((String) body.getOrDefault("bracketType", "SINGLE_ELIMINATION"))
            .isActive(!Boolean.FALSE.equals(body.get("isActive")))
            .build()));
    }

    @PutMapping("/modules/{moduleId}")
    public ResponseEntity<TournamentModule> updateModule(
        @PathVariable UUID moduleId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        TournamentModule module = moduleRepository.findByIdAndOrgId(moduleId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));
        if (body.containsKey("name")) module.setName((String) body.get("name"));
        if (body.containsKey("displayName")) module.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("bracketType")) module.setBracketType((String) body.get("bracketType"));
        if (body.containsKey("eventConfigId")) module.setEventConfigId(parseUuid(body.get("eventConfigId")));
        if (body.containsKey("isActive")) module.setActive(Boolean.TRUE.equals(body.get("isActive")));
        module.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(moduleRepository.save(module));
    }

    @GetMapping("/{tournamentId}/divisions")
    public ResponseEntity<List<Division>> listDivisions(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        List<UUID> moduleIds = moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId)
            .stream()
            .map(TournamentModule::getId)
            .toList();
        if (moduleIds.isEmpty()) {
            return ResponseEntity.ok(List.of());
        }
        return ResponseEntity.ok(divisionRepository.findByModuleIdInAndOrgIdAndIsActiveTrueOrderByNameAsc(moduleIds, orgId));
    }

    @PostMapping("/{tournamentId}/divisions")
    public ResponseEntity<Division> createDivision(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        String name = (String) body.get("name");
        return ResponseEntity.ok(divisionRepository.save(Division.builder()
            .orgId(orgId)
            .moduleId(UUID.fromString(String.valueOf(body.get("moduleId"))))
            .rankGroupId(UUID.fromString(String.valueOf(body.get("rankGroupId"))))
            .genderItemId(UUID.fromString(String.valueOf(body.get("genderItemId"))))
            .name(name)
            .displayName((String) body.getOrDefault("displayName", name))
            .minAge(parseInt(body.get("minAge")))
            .maxAge(parseInt(body.get("maxAge")))
            .minHeight(parseDecimal(body.get("minHeight")))
            .maxHeight(parseDecimal(body.get("maxHeight")))
            .minWeight(parseDecimal(body.get("minWeight")))
            .maxWeight(parseDecimal(body.get("maxWeight")))
            .pss(parseInt(body.get("pss")))
            .hogu(parseInt(body.get("hogu")))
            .isActive(!Boolean.FALSE.equals(body.get("isActive")))
            .build()));
    }

    @PutMapping("/divisions/{divisionId}")
    public ResponseEntity<Division> updateDivision(
        @PathVariable UUID divisionId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Division div = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));
        if (body.containsKey("name")) div.setName((String) body.get("name"));
        if (body.containsKey("displayName")) div.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("rankGroupId")) div.setRankGroupId(UUID.fromString(String.valueOf(body.get("rankGroupId"))));
        if (body.containsKey("genderItemId")) div.setGenderItemId(UUID.fromString(String.valueOf(body.get("genderItemId"))));
        if (body.containsKey("minAge")) div.setMinAge(parseInt(body.get("minAge")));
        if (body.containsKey("maxAge")) div.setMaxAge(parseInt(body.get("maxAge")));
        if (body.containsKey("minHeight")) div.setMinHeight(parseDecimal(body.get("minHeight")));
        if (body.containsKey("maxHeight")) div.setMaxHeight(parseDecimal(body.get("maxHeight")));
        if (body.containsKey("minWeight")) div.setMinWeight(parseDecimal(body.get("minWeight")));
        if (body.containsKey("maxWeight")) div.setMaxWeight(parseDecimal(body.get("maxWeight")));
        if (body.containsKey("pss")) div.setPss(parseInt(body.get("pss")));
        if (body.containsKey("hogu")) div.setHogu(parseInt(body.get("hogu")));
        if (body.containsKey("isActive")) div.setActive(Boolean.TRUE.equals(body.get("isActive")));
        div.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(divisionRepository.save(div));
    }

    @GetMapping("/divisions/{divisionId}/competitors")
    public ResponseEntity<List<Person>> getDivisionCompetitors(
        @PathVariable UUID divisionId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(divisionService.getCompetitorsForDivision(orgId, divisionId));
    }

    private static UUID parseUuid(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return UUID.fromString(String.valueOf(v));
    }

    private static Integer parseInt(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v));
    }

    private static BigDecimal parseDecimal(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return new BigDecimal(String.valueOf(v));
    }
}
