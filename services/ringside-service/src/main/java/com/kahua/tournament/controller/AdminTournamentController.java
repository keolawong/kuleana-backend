package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.EffectiveRulesResponse;
import com.kahua.tournament.dto.ScoreDtos.EmergencyRuleOverrideRequest;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.EffectiveRulesResolver;
import com.kahua.tournament.service.TournamentSseService;
import com.kahua.tournament.service.TrackerEventClient;
import com.kahua.tournament.security.TournamentTenantUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER')")
public class AdminTournamentController {

    private final TournamentRepository tournamentRepository;
    private final RingRepository ringRepository;
    private final EventConfigRepository eventConfigRepository;
    private final DivisionRepository divisionRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final PendingRosterChangeRepository pendingRosterChangeRepository;
    private final BracketAuditLogRepository bracketAuditLogRepository;
    private final ScoreEventRepository scoreEventRepository;
    private final EffectiveRulesResolver effectiveRulesResolver;
    private final TournamentSseService sseService;
    private final TrackerEventClient trackerEventClient;
    private final ObjectMapper objectMapper;

    @GetMapping
    public ResponseEntity<List<Tournament>> listTournaments(
        @RequestParam(defaultValue = "true") boolean includeArchived,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        List<Tournament> all = tournamentRepository.findByOrgIdOrderByCreatedAtUtcDesc(orgId);
        if (!includeArchived) {
            all = all.stream().filter(t -> !"ARCHIVED".equalsIgnoreCase(t.getStatus())).toList();
        }
        return ResponseEntity.ok(all);
    }

    @PostMapping
    public ResponseEntity<Tournament> createTournament(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Tournament saved = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name((String) body.getOrDefault("name", "Untitled Tournament"))
            .description((String) body.get("description"))
            .location((String) body.get("location"))
            .defaultMatchDurationInMinutes(body.get("defaultMatchDurationInMinutes") instanceof Number n ? n.intValue() : 4)
            .status((String) body.getOrDefault("status", "PLANNING"))
            .startsAtUtc(parseInstant(body.get("startsAtUtc")))
            .endsAtUtc(parseInstant(body.get("endsAtUtc")))
            .operationId(parseUuid(body.get("operationId")))
            .sourceFormId(parseUuid(body.get("sourceFormId")))
            .eventTimezone(body.get("eventTimezone") != null ? String.valueOf(body.get("eventTimezone")) : "America/Denver")
            .ageCutoffStrategy(body.get("ageCutoffStrategy") != null ? String.valueOf(body.get("ageCutoffStrategy")) : "EVENT_START_DATE")
            .ageCutoffDate(parseLocalDate(body.get("ageCutoffDate")))
            .settingsJson(objectMapper.createObjectNode())
            .build());
        trackerEventClient.emitTournamentHop(
            orgId, saved.getId(), "CREATED", "START", saved.getStatus(),
            resolveActorId(auth), "USER", List.of("ADMIN"),
            "TOURNAMENT_CREATED", "Tournament created",
            "create:" + saved.getId(),
            null, Map.of("tournamentId", saved.getId().toString(), "status", saved.getStatus())
        );
        trackerEventClient.emitAudit(
            orgId, "TOURNAMENT_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            saved.getId().toString(), resolveActorId(auth), "USER", List.of("ADMIN"),
            "TOURNAMENT_CREATED", "create:" + saved.getId(),
            null, Map.of("tournamentId", saved.getId().toString(), "status", saved.getStatus())
        );
        return ResponseEntity.ok(saved);
    }

    @PutMapping("/{tournamentId}")
    public ResponseEntity<Tournament> updateTournament(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        String previousStatus = tournament.getStatus();
        if (body.containsKey("name")) tournament.setName((String) body.get("name"));
        if (body.containsKey("description")) tournament.setDescription((String) body.get("description"));
        if (body.containsKey("location")) tournament.setLocation((String) body.get("location"));
        if (body.containsKey("status")) tournament.setStatus((String) body.get("status"));
        if (body.get("defaultMatchDurationInMinutes") instanceof Number n) {
            tournament.setDefaultMatchDurationInMinutes(n.intValue());
        }
        if (body.containsKey("startsAtUtc")) tournament.setStartsAtUtc(parseInstant(body.get("startsAtUtc")));
        if (body.containsKey("endsAtUtc")) tournament.setEndsAtUtc(parseInstant(body.get("endsAtUtc")));
        if (body.containsKey("operationId")) tournament.setOperationId(parseUuid(body.get("operationId")));
        if (body.containsKey("sourceFormId")) tournament.setSourceFormId(parseUuid(body.get("sourceFormId")));
        if (body.containsKey("eventTimezone") && body.get("eventTimezone") != null) {
            tournament.setEventTimezone(String.valueOf(body.get("eventTimezone")));
        }
        if (body.containsKey("ageCutoffStrategy") && body.get("ageCutoffStrategy") != null) {
            tournament.setAgeCutoffStrategy(String.valueOf(body.get("ageCutoffStrategy")));
        }
        if (body.containsKey("ageCutoffDate")) tournament.setAgeCutoffDate(parseLocalDate(body.get("ageCutoffDate")));
        tournament.setUpdatedAtUtc(Instant.now());
        Tournament saved = tournamentRepository.save(tournament);
        String newStatus = saved.getStatus();
        boolean statusChanged = newStatus != null && !newStatus.equalsIgnoreCase(previousStatus);
        String stepKey = "CONFIGURED";
        String hopAction = "ADVANCE";
        String reasonCode = "TOURNAMENT_UPDATED";
        String summary = "Tournament configuration updated";
        if (statusChanged) {
            String normalizedStatus = newStatus.trim().toUpperCase(java.util.Locale.ROOT);
            if ("IN_PROGRESS".equals(normalizedStatus) || "ACTIVE".equals(normalizedStatus)
                || "STARTED".equals(normalizedStatus) || "LIVE".equals(normalizedStatus)) {
                stepKey = "STARTED";
                reasonCode = "TOURNAMENT_STARTED";
                summary = "Tournament started";
            } else if ("COMPLETED".equals(normalizedStatus) || "FINISHED".equals(normalizedStatus)
                || "FINALIZED".equals(normalizedStatus) || "ARCHIVED".equals(normalizedStatus)) {
                stepKey = "COMPLETED";
                hopAction = "COMPLETE";
                reasonCode = "TOURNAMENT_COMPLETED";
                summary = "Tournament completed";
            }
        }
        Map<String, Object> beforeMap = previousStatus != null ? Map.of("status", previousStatus) : null;
        Map<String, Object> afterMap = new java.util.LinkedHashMap<>();
        afterMap.put("tournamentId", saved.getId().toString());
        if (newStatus != null) afterMap.put("status", newStatus);
        afterMap.put("defaultMatchDurationInMinutes", saved.getDefaultMatchDurationInMinutes());
        if (saved.getOperationId() != null) afterMap.put("operationId", saved.getOperationId().toString());
        if (saved.getSourceFormId() != null) afterMap.put("sourceFormId", saved.getSourceFormId().toString());
        if (saved.getEventTimezone() != null) afterMap.put("eventTimezone", saved.getEventTimezone());
        if (saved.getAgeCutoffStrategy() != null) afterMap.put("ageCutoffStrategy", saved.getAgeCutoffStrategy());
        trackerEventClient.emitTournamentHop(
            orgId, saved.getId(), stepKey, hopAction, newStatus,
            resolveActorId(auth), "USER", List.of("ADMIN"),
            reasonCode, summary,
            "update:" + saved.getUpdatedAtUtc().toEpochMilli(),
            beforeMap, afterMap
        );
        trackerEventClient.emitAudit(
            orgId, "TOURNAMENT_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            saved.getId().toString(), resolveActorId(auth), "USER", List.of("ADMIN"),
            "TOURNAMENT_UPDATED", "update:" + saved.getUpdatedAtUtc().toEpochMilli(),
            null, Map.of("tournamentId", saved.getId().toString(), "status", saved.getStatus())
        );
        return ResponseEntity.ok(saved);
    }

    private static String resolveActorId(Authentication auth) {
        return auth != null && auth.getName() != null ? auth.getName() : null;
    }

    private static UUID parseUuid(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : UUID.fromString(s);
    }

    private static LocalDate parseLocalDate(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
    }

    private static Instant parseInstant(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) return null;
        return s.length() == 10 ? Instant.parse(s + "T00:00:00Z") : Instant.parse(s);
    }

    @GetMapping("/{tournamentId}/command-center")
    public ResponseEntity<?> getCommandCenter(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        List<Ring> rings = ringRepository.findByTournamentIdOrderByDisplayOrderAsc(tournamentId);
        List<DivisionRun> divisions = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId);
        List<EventConfig> configs = eventConfigRepository.findByOrgIdOrderByNameAsc(orgId);
        List<PendingRosterChange> pendingChanges = pendingRosterChangeRepository
            .findByTournamentIdAndStatusOrderByCreatedAtUtcDesc(tournamentId, "PENDING");

        return ResponseEntity.ok(Map.of(
            "tournament", tournament,
            "rings", rings,
            "divisions", divisions,
            "eventConfigs", configs,
            "pendingRosterChanges", pendingChanges
        ));
    }

    @PostMapping("/{tournamentId}/rings")
    public ResponseEntity<Ring> createRing(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Ring ring = ringRepository.save(Ring.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .name((String) body.getOrDefault("name", "Ring"))
            .displayOrder(((Number) body.getOrDefault("displayOrder", 0)).intValue())
            .assignedOperatorName((String) body.get("assignedOperatorName"))
            .status("IDLE")
            .build());
        trackerEventClient.emitAudit(
            orgId, "RING_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            ring.getId().toString(), resolveActorId(auth), "USER", List.of("ADMIN"),
            "RING_CREATED", "create:" + ring.getId(),
            null, Map.of("ringId", ring.getId().toString(), "tournamentId", tournamentId.toString(), "displayOrder", ring.getDisplayOrder())
        );
        return ResponseEntity.ok(ring);
    }

    @GetMapping("/{tournamentId}/event-configs")
    public ResponseEntity<List<EventConfig>> listEventConfigs(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        return ResponseEntity.ok(eventConfigRepository.findByOrgIdOrderByNameAsc(orgId));
    }

    @PostMapping("/{tournamentId}/event-configs")
    public ResponseEntity<EventConfig> createEventConfig(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        String scoringEngineType = (String) body.getOrDefault("scoringEngineType", "SINGLE_ELIMINATION");
        String scoreboardTemplate = (String) body.getOrDefault("scoreboardTemplate", "ADAPTIVE_V2");
        JsonNode rawRules = objectMapper.valueToTree(body.getOrDefault("rulesJson", Map.of()));
        JsonNode normalizedRules = effectiveRulesResolver.normalizeToV2Json(rawRules, scoringEngineType, scoreboardTemplate, null);
        EventConfig cfg = eventConfigRepository.save(EventConfig.builder()
            .orgId(orgId)
            .code((String) body.get("code"))
            .name((String) body.get("name"))
            .scoringEngineType(scoringEngineType)
            .scoreboardTemplate(scoreboardTemplate)
            .rulesJson(normalizedRules)
            .build());
        trackerEventClient.emitAudit(
            orgId, "TOURNAMENT_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            cfg.getId().toString(), resolveActorId(auth), "USER", List.of("ADMIN"),
            "EVENT_CONFIG_CREATED", "create:" + cfg.getId(),
            null, Map.of("eventConfigId", cfg.getId().toString(), "scoringEngineType", cfg.getScoringEngineType(), "scoreboardTemplate", cfg.getScoreboardTemplate())
        );
        return ResponseEntity.ok(cfg);
    }

    @PutMapping("/{tournamentId}/event-configs/{eventConfigId}")
    public ResponseEntity<EventConfig> updateEventConfig(
        @PathVariable UUID tournamentId,
        @PathVariable UUID eventConfigId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        EventConfig cfg = eventConfigRepository.findByIdAndOrgId(eventConfigId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("EventConfig not found"));
        if (body.containsKey("name")) cfg.setName((String) body.get("name"));
        if (body.containsKey("code")) cfg.setCode((String) body.get("code"));
        if (body.containsKey("scoringEngineType")) cfg.setScoringEngineType((String) body.get("scoringEngineType"));
        if (body.containsKey("scoreboardTemplate")) cfg.setScoreboardTemplate((String) body.get("scoreboardTemplate"));
        if (body.containsKey("rulesJson")) {
            JsonNode rawRules = objectMapper.valueToTree(body.get("rulesJson"));
            cfg.setRulesJson(effectiveRulesResolver.normalizeToV2Json(
                rawRules, cfg.getScoringEngineType(), cfg.getScoreboardTemplate(), null
            ));
        }
        cfg.setUpdatedAtUtc(Instant.now());
        EventConfig saved = eventConfigRepository.save(cfg);
        trackerEventClient.emitAudit(
            orgId, "TOURNAMENT_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            saved.getId().toString(), resolveActorId(auth), "USER", List.of("ADMIN"),
            "EVENT_CONFIG_UPDATED", "update:" + saved.getUpdatedAtUtc().toEpochMilli(),
            null, Map.of("eventConfigId", saved.getId().toString(), "scoringEngineType", saved.getScoringEngineType(), "scoreboardTemplate", saved.getScoreboardTemplate())
        );
        return ResponseEntity.ok(saved);
    }

    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/assign-ring")
    public ResponseEntity<DivisionRun> assignDivisionToRing(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        DivisionRun div = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        String ringIdStr = (String) body.get("ringId");
        div.setRingId(ringIdStr != null ? UUID.fromString(ringIdStr) : null);
        if (body.containsKey("sequenceOrder")) {
            div.setSequenceOrder(((Number) body.get("sequenceOrder")).intValue());
        }
        div.setUpdatedAtUtc(Instant.now());
        DivisionRun saved = divisionRunRepository.save(div);
        UUID divisionExternalId = saved.getDivisionId() != null ? saved.getDivisionId() : saved.getId();
        Map<String, Object> afterMap = new java.util.LinkedHashMap<>();
        afterMap.put("divisionRunId", saved.getId().toString());
        afterMap.put("sequenceOrder", saved.getSequenceOrder());
        if (saved.getRingId() != null) afterMap.put("ringId", saved.getRingId().toString());
        UUID divTournamentId = saved.getTournamentId() != null ? saved.getTournamentId() : tournamentId;
        trackerEventClient.emitDivisionHop(
            orgId, divTournamentId, divisionExternalId, "ASSIGNED_TO_RING", "ADVANCE", saved.getStatus(),
            resolveActorId(auth), "USER", List.of("ADMIN"),
            "RING_ASSIGNMENT", "Division assigned to ring",
            "ring:" + saved.getUpdatedAtUtc().toEpochMilli(),
            null, afterMap
        );
        return ResponseEntity.ok(saved);
    }

    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/event-config")
    public ResponseEntity<DivisionRun> assignEventConfigToDivision(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, String> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        DivisionRun div = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        if (div.getRulesLockedAtUtc() != null) {
            throw new IllegalStateException("Division rules are locked once started");
        }
        UUID configId = UUID.fromString(body.get("eventConfigId"));
        eventConfigRepository.findByIdAndOrgId(configId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("EventConfig not found"));
        div.setEventConfigId(configId);
        div.setUpdatedAtUtc(Instant.now());
        DivisionRun saved = divisionRunRepository.save(div);
        UUID divisionExternalId = saved.getDivisionId() != null ? saved.getDivisionId() : saved.getId();
        Map<String, Object> afterMap = new java.util.LinkedHashMap<>();
        afterMap.put("divisionRunId", saved.getId().toString());
        afterMap.put("sequenceOrder", saved.getSequenceOrder());
        if (saved.getRingId() != null) afterMap.put("ringId", saved.getRingId().toString());
        UUID divTournamentId = saved.getTournamentId() != null ? saved.getTournamentId() : tournamentId;
        trackerEventClient.emitDivisionHop(
            orgId, divTournamentId, divisionExternalId, "ASSIGNED_TO_RING", "ADVANCE", saved.getStatus(),
            resolveActorId(auth), "USER", List.of("ADMIN"),
            "RING_ASSIGNMENT", "Division assigned to ring",
            "ring:" + saved.getUpdatedAtUtc().toEpochMilli(),
            null, afterMap
        );
        return ResponseEntity.ok(saved);
    }

    @GetMapping({
        "/{tournamentId}/divisions/{divisionRunId}/effective-rules",
        "/{tournamentId}/divisions/{divisionRunId}/overrides"
    })
    public ResponseEntity<EffectiveRulesResponse> getDivisionRunEffectiveRules(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        Division division = divRun.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(divRun.getDivisionId(), orgId).orElse(null)
            : null;
        EventConfig cfg = divRun.getEventConfigId() != null
            ? eventConfigRepository.findById(divRun.getEventConfigId()).orElse(null)
            : null;
        JsonNode effective = effectiveRulesResolver.resolveJsonForDivisionRun(cfg, division, divRun);
        return ResponseEntity.ok(new EffectiveRulesResponse(
            divRun.getDivisionId(),
            divRun.getId(),
            divRun.getEventConfigId(),
            divRun.getRulesLockedAtUtc() != null,
            divRun.getRulesLockedAtUtc(),
            divRun.getRuleOverridesJson(),
            divRun.getLockedRulesJson(),
            effective
        ));
    }

    @PatchMapping({
        "/{tournamentId}/divisions/{divisionRunId}/rule-overrides",
        "/{tournamentId}/divisions/{divisionRunId}/overrides"
    })
    public ResponseEntity<EffectiveRulesResponse> patchDivisionRunRuleOverrides(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody(required = false) JsonNode body,
        @RequestParam(defaultValue = "REPLACE") String mode,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        if (divRun.getRulesLockedAtUtc() != null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "DivisionRun rules are locked. Tournament Admins must use emergency-override with a reasonCode."
            );
        }
        JsonNode incoming = (body != null && body.has("ruleOverrides")) ? body.get("ruleOverrides") : body;
        if (incoming == null || incoming.isNull() || (incoming.isObject() && incoming.isEmpty())) {
            divRun.setRuleOverridesJson(null);
        } else if ("MERGE".equalsIgnoreCase(mode) && divRun.getRuleOverridesJson() != null && divRun.getRuleOverridesJson().isObject()) {
            divRun.setRuleOverridesJson(effectiveRulesResolver.deepMerge(divRun.getRuleOverridesJson(), incoming));
        } else {
            divRun.setRuleOverridesJson(incoming);
        }
        divRun.setUpdatedAtUtc(Instant.now());
        DivisionRun saved = divisionRunRepository.save(divRun);

        Division division = saved.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(saved.getDivisionId(), orgId).orElse(null)
            : null;
        EventConfig cfg = saved.getEventConfigId() != null
            ? eventConfigRepository.findById(saved.getEventConfigId()).orElse(null)
            : null;
        JsonNode effective = effectiveRulesResolver.resolveJsonForDivisionRun(cfg, division, saved);
        return ResponseEntity.ok(new EffectiveRulesResponse(
            saved.getDivisionId(),
            saved.getId(),
            saved.getEventConfigId(),
            false,
            null,
            saved.getRuleOverridesJson(),
            saved.getLockedRulesJson(),
            effective
        ));
    }

    @PostMapping("/{tournamentId}/divisions/overrides/bulk")
    public ResponseEntity<List<EffectiveRulesResponse>> bulkApplyDivisionRunRuleOverrides(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) body.getOrDefault("divisionRunIds", body.getOrDefault("divisionIds", List.of()));
        JsonNode ruleOverrides = body.containsKey("ruleOverrides") ? objectMapper.valueToTree(body.get("ruleOverrides")) : null;
        boolean replaceMode = "REPLACE".equalsIgnoreCase(String.valueOf(body.getOrDefault("mode", "MERGE")));

        List<EffectiveRulesResponse> responses = new java.util.ArrayList<>();
        for (String idStr : ids) {
            UUID runId = UUID.fromString(idStr);
            DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(runId, orgId)
                .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found: " + runId));
            if (divRun.getRulesLockedAtUtc() != null) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "DivisionRun " + runId + " is locked; use emergency-override with a reasonCode."
                );
            }
            if (ruleOverrides == null || ruleOverrides.isNull() || (ruleOverrides.isObject() && ruleOverrides.isEmpty())) {
                divRun.setRuleOverridesJson(null);
            } else if (!replaceMode && divRun.getRuleOverridesJson() != null && divRun.getRuleOverridesJson().isObject()) {
                divRun.setRuleOverridesJson(effectiveRulesResolver.deepMerge(divRun.getRuleOverridesJson(), ruleOverrides));
            } else {
                divRun.setRuleOverridesJson(ruleOverrides.deepCopy());
            }
            divRun.setUpdatedAtUtc(Instant.now());
            DivisionRun saved = divisionRunRepository.save(divRun);
            Division division = saved.getDivisionId() != null
                ? divisionRepository.findByIdAndOrgId(saved.getDivisionId(), orgId).orElse(null)
                : null;
            EventConfig cfg = saved.getEventConfigId() != null
                ? eventConfigRepository.findById(saved.getEventConfigId()).orElse(null)
                : null;
            JsonNode effective = effectiveRulesResolver.resolveJsonForDivisionRun(cfg, division, saved);
            responses.add(new EffectiveRulesResponse(
                saved.getDivisionId(),
                saved.getId(),
                saved.getEventConfigId(),
                false,
                null,
                saved.getRuleOverridesJson(),
                saved.getLockedRulesJson(),
                effective
            ));
        }
        if (!responses.isEmpty()) {
            trackerEventClient.emitAudit(
                orgId, "BULK_RULE_OVERRIDE_APPLIED", TrackerEventClient.ENTITY_TOURNAMENT_RULES,
                tournamentId.toString(), resolveActorId(auth), "USER", List.of("ADMIN"),
                "BULK_RULE_OVERRIDE", "bulk:" + responses.size() + ":" + Instant.now().toEpochMilli(),
                null, Map.of("tournamentId", tournamentId.toString(), "divisionRunCount", responses.size(), "mode", replaceMode ? "REPLACE" : "MERGE")
            );
        }
        return ResponseEntity.ok(responses);
    }

    /**
     * FR-1.5: Controlled Mid-Event Emergency Override (ADMIN_ONLY).
     * Requires a mandatory reasonCode (+ optional note) and appends immutable audit entries
     * to both bracket_audit_log and score_events (broadcasting over SSE).
     */
    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/emergency-override")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER')")
    public ResponseEntity<EffectiveRulesResponse> emergencyUnlockAndOverride(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @Valid @RequestBody EmergencyRuleOverrideRequest request,
        Authentication auth
    ) {
        if (request.reasonCode() == null || request.reasonCode().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reasonCode is required for emergency rule override");
        }
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        Division division = divRun.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(divRun.getDivisionId(), orgId).orElse(null)
            : null;
        EventConfig cfg = divRun.getEventConfigId() != null
            ? eventConfigRepository.findById(divRun.getEventConfigId()).orElse(null)
            : null;

        JsonNode beforeRules = effectiveRulesResolver.resolveJsonForDivisionRun(cfg, division, divRun);
        JsonNode updatedLockedRules;
        if (request.lockedRules() != null && request.lockedRules().isObject()) {
            updatedLockedRules = effectiveRulesResolver.normalizeToV2Json(
                request.lockedRules(),
                cfg != null ? cfg.getScoringEngineType() : null,
                cfg != null ? cfg.getScoreboardTemplate() : null,
                divRun.getBracketType()
            );
        } else if (request.ruleOverrides() != null && request.ruleOverrides().isObject()) {
            JsonNode mergedOverrides = divRun.getRuleOverridesJson() != null && divRun.getRuleOverridesJson().isObject()
                ? effectiveRulesResolver.deepMerge(divRun.getRuleOverridesJson(), request.ruleOverrides())
                : request.ruleOverrides().deepCopy();
            divRun.setRuleOverridesJson(mergedOverrides);
            updatedLockedRules = effectiveRulesResolver.deepMerge(beforeRules, request.ruleOverrides());
            if (updatedLockedRules instanceof ObjectNode obj) {
                obj.put("schemaVersion", 2);
            }
        } else {
            updatedLockedRules = effectiveRulesResolver.computeUnlockedEffectiveJson(cfg, division, divRun);
        }

        Instant now = Instant.now();
        divRun.setLockedRulesJson(updatedLockedRules);
        divRun.setRulesLockedAtUtc(now);
        divRun.setUpdatedAtUtc(now);
        DivisionRun saved = divisionRunRepository.save(divRun);

        // Append immutable audit log entry
        bracketAuditLogRepository.save(BracketAuditLog.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .divisionRunId(saved.getId())
            .actionType("EMERGENCY_RULE_OVERRIDE")
            .reasonCode(request.reasonCode().trim())
            .reason(request.note() != null ? request.note().trim() : request.reasonCode().trim())
            .beforeSnapshotJson(beforeRules)
            .afterSnapshotJson(updatedLockedRules)
            .createdAtUtc(now)
            .build());

        // Append immutable ScoreEvent & broadcast over SSE so live rings immediately refresh rules
        long nextSeq = scoreEventRepository.findMaxSeqNoByTournamentId(tournamentId) + 1;
        ObjectNode eventPayload = objectMapper.createObjectNode();
        eventPayload.put("divisionRunId", saved.getId().toString());
        eventPayload.put("reasonCode", request.reasonCode().trim());
        if (request.note() != null) eventPayload.put("note", request.note().trim());
        eventPayload.set("lockedRulesJson", updatedLockedRules);

        ScoreEvent auditEvent = scoreEventRepository.save(ScoreEvent.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .ringId(saved.getRingId())
            .seqNo(nextSeq)
            .eventType("EMERGENCY_RULE_OVERRIDE")
            .payloadJson(eventPayload)
            .reasonCode(request.reasonCode().trim())
            .idempotencyKey(UUID.randomUUID())
            .createdAtUtc(now)
            .build());
        sseService.broadcast(auditEvent);

        UUID divisionExternalId = saved.getDivisionId() != null ? saved.getDivisionId() : saved.getId();
        UUID divTournamentId = saved.getTournamentId() != null ? saved.getTournamentId() : tournamentId;
        trackerEventClient.emitDivisionHop(
            orgId, divTournamentId, divisionExternalId, "EMERGENCY_RULE_OVERRIDE", "ADVANCE", saved.getStatus(),
            resolveActorId(auth), "USER", List.of("ADMIN"),
            request.reasonCode().trim(), "Emergency rule override applied",
            "override:" + auditEvent.getId(),
            null, Map.of("divisionRunId", saved.getId().toString(), "reasonCode", request.reasonCode().trim(), "rulesLocked", true)
        );

        return ResponseEntity.ok(new EffectiveRulesResponse(
            saved.getDivisionId(),
            saved.getId(),
            saved.getEventConfigId(),
            true,
            saved.getRulesLockedAtUtc(),
            saved.getRuleOverridesJson(),
            saved.getLockedRulesJson(),
            updatedLockedRules
        ));
    }

    @PutMapping("/{tournamentId}/terminology")
    public ResponseEntity<Tournament> updateTerminology(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Tournament t = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        ObjectNode settings = t.getSettingsJson() != null && t.getSettingsJson().isObject()
            ? (ObjectNode) t.getSettingsJson().deepCopy()
            : objectMapper.createObjectNode();
        settings.set("terminology", objectMapper.valueToTree(body));
        t.setSettingsJson(settings);
        t.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(tournamentRepository.save(t));
    }

    @PostMapping("/{tournamentId}/broadcast")
    public ResponseEntity<Tournament> setBroadcastBanner(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, String> body,
        Authentication auth
    ) {
        UUID orgId = TournamentTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        Tournament t = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        ObjectNode settings = t.getSettingsJson() != null && t.getSettingsJson().isObject()
            ? (ObjectNode) t.getSettingsJson().deepCopy()
            : objectMapper.createObjectNode();
        String message = body.get("message");
        if (message == null || message.isBlank()) {
            settings.remove("broadcastBanner");
        } else {
            settings.put("broadcastBanner", message);
        }
        t.setSettingsJson(settings);
        t.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(tournamentRepository.save(t));
    }
}
