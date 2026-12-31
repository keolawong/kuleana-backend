package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.BulkRuleOverrideRequest;
import com.kahua.tournament.dto.ScoreDtos.EffectiveRulesResponse;
import com.kahua.tournament.entity.Division;
import com.kahua.tournament.entity.EventConfig;
import com.kahua.tournament.entity.Person;
import com.kahua.tournament.entity.TournamentModule;
import com.kahua.tournament.repository.DivisionRepository;
import com.kahua.tournament.repository.EventConfigRepository;
import com.kahua.tournament.repository.TournamentModuleRepository;
import com.kahua.tournament.service.BracketService;
import com.kahua.tournament.service.DivisionService;
import com.kahua.tournament.service.EffectiveRulesResolver;
import com.kahua.tournament.service.TrackerEventClient;
import com.kahua.tournament.security.TournamentTenantUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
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
    private final EventConfigRepository eventConfigRepository;
    private final DivisionService divisionService;
    private final BracketService bracketService;
    private final EffectiveRulesResolver effectiveRulesResolver;
    private final TrackerEventClient trackerEventClient;
    private final ObjectMapper objectMapper;

    @GetMapping("/{tournamentId}/modules")
    public ResponseEntity<List<TournamentModule>> listModules(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        return ResponseEntity.ok(moduleRepository.findByTournamentIdAndOrgIdOrderByNameAsc(tournamentId, orgId));
    }

    @PostMapping("/{tournamentId}/modules")
    public ResponseEntity<TournamentModule> createModule(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        String name = (String) body.get("name");
        TournamentModule saved = moduleRepository.save(TournamentModule.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .eventConfigId(parseUuid(body.get("eventConfigId")))
            .collectionItemId(parseUuid(body.get("collectionItemId")))
            .name(name)
            .displayName((String) body.getOrDefault("displayName", name))
            .bracketType((String) body.getOrDefault("bracketType", "SINGLE_ELIMINATION"))
            .isActive(!Boolean.FALSE.equals(body.get("isActive")))
            .build());
        trackerEventClient.emitAudit(
            orgId, "MODULE_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            saved.getId().toString(), auth != null ? auth.getName() : null, "USER", List.of("ADMIN"),
            "MODULE_CREATED", "create:" + saved.getId(),
            null, Map.of("moduleId", saved.getId().toString(), "tournamentId", tournamentId.toString(), "bracketType", saved.getBracketType())
        );
        return ResponseEntity.ok(saved);
    }

    @PutMapping("/modules/{moduleId}")
    public ResponseEntity<TournamentModule> updateModule(
        @PathVariable UUID moduleId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        TournamentModule module = moduleRepository.findByIdAndOrgId(moduleId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));
        if (body.containsKey("name")) module.setName((String) body.get("name"));
        if (body.containsKey("displayName")) module.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("bracketType")) module.setBracketType((String) body.get("bracketType"));
        if (body.containsKey("eventConfigId")) module.setEventConfigId(parseUuid(body.get("eventConfigId")));
        if (body.containsKey("isActive")) module.setActive(Boolean.TRUE.equals(body.get("isActive")));
        module.setUpdatedAtUtc(Instant.now());
        TournamentModule saved = moduleRepository.save(module);
        trackerEventClient.emitAudit(
            orgId, "MODULE_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            saved.getId().toString(), auth != null ? auth.getName() : null, "USER", List.of("ADMIN"),
            "MODULE_UPDATED", "update:" + saved.getUpdatedAtUtc().toEpochMilli(),
            null, Map.of("moduleId", saved.getId().toString(), "tournamentId", saved.getTournamentId().toString(), "bracketType", saved.getBracketType())
        );
        return ResponseEntity.ok(saved);
    }

    @GetMapping("/{tournamentId}/divisions")
    public ResponseEntity<List<Division>> listDivisions(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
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
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Division saved = divisionRepository.save(buildDivisionFromMap(orgId, body));
        trackerEventClient.emitDivisionHop(
            orgId, tournamentId, saved.getId(), "CREATED", "START", "CREATED",
            auth != null ? auth.getName() : null, "USER", List.of("ADMIN"),
            "DIVISION_CREATED", "Division created", "init:" + saved.getId(),
            null, Map.of("divisionId", saved.getId().toString(), "moduleId", saved.getModuleId().toString(), "tournamentId", tournamentId.toString())
        );
        bracketService.syncBracketsForDivisions(orgId, List.of(saved));
        return ResponseEntity.ok(saved);
    }

    @PostMapping("/{tournamentId}/divisions/bulk")
    public ResponseEntity<List<Division>> createDivisionsBulk(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        UUID defaultModuleId = parseUuid(body.get("moduleId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.getOrDefault("divisions", List.of());
        List<Division> toSave = new ArrayList<>();
        for (Map<String, Object> item : items) {
            if (item.get("moduleId") == null && defaultModuleId != null) {
                item = new java.util.HashMap<>(item);
                item.put("moduleId", defaultModuleId.toString());
            }
            toSave.add(buildDivisionFromMap(orgId, item));
        }
        List<Division> saved = divisionRepository.saveAll(toSave);
        for (Division div : saved) {
            trackerEventClient.emitDivisionHop(
                orgId, tournamentId, div.getId(), "CREATED", "START", "CREATED",
                auth != null ? auth.getName() : null, "USER", List.of("ADMIN"),
                "DIVISION_CREATED", "Division created", "init:" + div.getId(),
                null, Map.of("divisionId", div.getId().toString(), "moduleId", div.getModuleId().toString(), "tournamentId", tournamentId.toString())
            );
        }
        bracketService.syncBracketsForDivisions(orgId, saved);
        return ResponseEntity.ok(saved);
    }

    @PutMapping("/divisions/{divisionId}")
    public ResponseEntity<Division> updateDivision(
        @PathVariable UUID divisionId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Division div = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));
        if (body.containsKey("name")) div.setName((String) body.get("name"));
        if (body.containsKey("displayName")) div.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("rankGroupId")) div.setRankGroupId(parseUuid(body.get("rankGroupId")));
        if (body.containsKey("genderItemId")) div.setGenderItemId(parseUuid(body.get("genderItemId")));
        if (body.containsKey("criteriaJson")) div.setCriteriaJson(parseJsonNode(body.get("criteriaJson")));
        if (body.containsKey("ruleOverridesJson")) {
            div.setRuleOverridesJson(body.get("ruleOverridesJson") == null ? null : parseJsonNode(body.get("ruleOverridesJson")));
        }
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
        Division saved = divisionRepository.save(div);
        bracketService.syncBracketsForDivisions(orgId, List.of(saved));
        return ResponseEntity.ok(saved);
    }

    @GetMapping("/divisions/{divisionId}/rule-overrides")
    public ResponseEntity<EffectiveRulesResponse> getDivisionRuleOverrides(
        @PathVariable UUID divisionId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Division div = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));
        EventConfig cfg = resolveEventConfigForDivision(div, orgId);
        JsonNode effective = effectiveRulesResolver.resolveJsonForDivision(cfg, div);
        return ResponseEntity.ok(new EffectiveRulesResponse(
            div.getId(),
            null,
            cfg != null ? cfg.getId() : null,
            false,
            null,
            div.getRuleOverridesJson(),
            null,
            effective
        ));
    }

    @PatchMapping("/divisions/{divisionId}/rule-overrides")
    public ResponseEntity<EffectiveRulesResponse> patchDivisionRuleOverrides(
        @PathVariable UUID divisionId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) JsonNode body,
        @RequestParam(defaultValue = "REPLACE") String mode,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Division div = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));

        JsonNode incoming = (body != null && body.has("ruleOverrides")) ? body.get("ruleOverrides") : body;
        if (incoming == null || incoming.isNull() || (incoming.isObject() && incoming.isEmpty())) {
            div.setRuleOverridesJson(null);
        } else if ("MERGE".equalsIgnoreCase(mode) && div.getRuleOverridesJson() != null && div.getRuleOverridesJson().isObject()) {
            div.setRuleOverridesJson(effectiveRulesResolver.deepMerge(div.getRuleOverridesJson(), incoming));
        } else {
            div.setRuleOverridesJson(incoming);
        }
        div.setUpdatedAtUtc(Instant.now());
        Division saved = divisionRepository.save(div);

        EventConfig cfg = resolveEventConfigForDivision(saved, orgId);
        JsonNode effective = effectiveRulesResolver.resolveJsonForDivision(cfg, saved);
        return ResponseEntity.ok(new EffectiveRulesResponse(
            saved.getId(),
            null,
            cfg != null ? cfg.getId() : null,
            false,
            null,
            saved.getRuleOverridesJson(),
            null,
            effective
        ));
    }

    @PostMapping("/{tournamentId}/divisions/bulk-rule-overrides")
    public ResponseEntity<List<EffectiveRulesResponse>> bulkApplyDivisionRuleOverrides(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @Valid @RequestBody BulkRuleOverrideRequest request,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        boolean replaceMode = "REPLACE".equalsIgnoreCase(request.mode());
        List<EffectiveRulesResponse> responses = new ArrayList<>();

        for (UUID divisionId : request.divisionIds()) {
            Division div = divisionRepository.findByIdAndOrgId(divisionId, orgId)
                .orElseThrow(() -> new IllegalArgumentException("Division not found: " + divisionId));
            if (request.ruleOverrides() == null || request.ruleOverrides().isNull()
                || (request.ruleOverrides().isObject() && request.ruleOverrides().isEmpty())) {
                div.setRuleOverridesJson(null);
            } else if (!replaceMode && div.getRuleOverridesJson() != null && div.getRuleOverridesJson().isObject()) {
                div.setRuleOverridesJson(effectiveRulesResolver.deepMerge(div.getRuleOverridesJson(), request.ruleOverrides()));
            } else {
                div.setRuleOverridesJson(request.ruleOverrides().deepCopy());
            }
            div.setUpdatedAtUtc(Instant.now());
            Division saved = divisionRepository.save(div);
            EventConfig cfg = resolveEventConfigForDivision(saved, orgId);
            JsonNode effective = effectiveRulesResolver.resolveJsonForDivision(cfg, saved);
            responses.add(new EffectiveRulesResponse(
                saved.getId(),
                null,
                cfg != null ? cfg.getId() : null,
                false,
                null,
                saved.getRuleOverridesJson(),
                null,
                effective
            ));
        }

        if (!responses.isEmpty()) {
            trackerEventClient.emitAudit(
                orgId, "BULK_RULE_OVERRIDE_APPLIED", TrackerEventClient.ENTITY_TOURNAMENT_RULES,
                tournamentId.toString(), auth != null ? auth.getName() : null, "USER", List.of("ADMIN"),
                "BULK_RULE_OVERRIDE", "bulk-div:" + responses.size() + ":" + Instant.now().toEpochMilli(),
                null, Map.of("tournamentId", tournamentId.toString(), "divisionCount", responses.size(), "mode", replaceMode ? "REPLACE" : "MERGE")
            );
        }

        return ResponseEntity.ok(responses);
    }

    @PostMapping("/modules/{moduleId}/divisions/preview-count")
    public ResponseEntity<DivisionService.DivisionPreviewResult> previewDivisionMatches(
        @PathVariable UUID moduleId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Map<String, Object> specMap = new java.util.HashMap<>(body);
        specMap.put("moduleId", moduleId.toString());
        if (!specMap.containsKey("name")) {
            specMap.put("name", "Preview");
        }
        Division spec = buildDivisionFromMap(orgId, specMap);
        return ResponseEntity.ok(divisionService.previewDivisionMatches(orgId, moduleId, spec));
    }

    @GetMapping("/modules/{moduleId}/coverage")
    public ResponseEntity<DivisionService.EventCoverageSummary> getModuleCoverage(
        @PathVariable UUID moduleId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        return ResponseEntity.ok(divisionService.getEventCoverageSummary(orgId, moduleId));
    }

    private EventConfig resolveEventConfigForDivision(Division div, UUID orgId) {
        if (div.getModuleId() == null) return null;
        return moduleRepository.findByIdAndOrgId(div.getModuleId(), orgId)
            .map(TournamentModule::getEventConfigId)
            .flatMap(eventConfigRepository::findById)
            .orElse(null);
    }

    private Division buildDivisionFromMap(UUID orgId, Map<String, Object> body) {
        String name = (String) body.get("name");
        return Division.builder()
            .orgId(orgId)
            .moduleId(UUID.fromString(String.valueOf(body.get("moduleId"))))
            .rankGroupId(parseUuid(body.get("rankGroupId")))
            .genderItemId(parseUuid(body.get("genderItemId")))
            .criteriaJson(parseJsonNode(body.get("criteriaJson")))
            .ruleOverridesJson(body.get("ruleOverridesJson") == null ? null : parseJsonNode(body.get("ruleOverridesJson")))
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
            .build();
    }

    private JsonNode parseJsonNode(Object v) {
        if (v == null) return JsonNodeFactory.instance.objectNode();
        if (v instanceof JsonNode node) return node;
        return objectMapper.valueToTree(v);
    }

    @GetMapping("/divisions/{divisionId}/competitors")
    public ResponseEntity<List<Person>> getDivisionCompetitors(
        @PathVariable UUID divisionId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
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
