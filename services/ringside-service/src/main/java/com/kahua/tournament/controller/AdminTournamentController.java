package com.kahua.tournament.controller;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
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
    private final DivisionRunRepository divisionRunRepository;
    private final PendingRosterChangeRepository pendingRosterChangeRepository;
    private final ObjectMapper objectMapper;

    @GetMapping
    public ResponseEntity<List<Tournament>> listTournaments(
        @RequestParam(defaultValue = "true") boolean includeArchived,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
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
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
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
        return ResponseEntity.ok(saved);
    }

    @PutMapping("/{tournamentId}")
    public ResponseEntity<Tournament> updateTournament(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Tournament tournament = tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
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
        return ResponseEntity.ok(tournamentRepository.save(tournament));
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
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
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
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Ring ring = ringRepository.save(Ring.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .name((String) body.getOrDefault("name", "Ring"))
            .displayOrder(((Number) body.getOrDefault("displayOrder", 0)).intValue())
            .assignedOperatorName((String) body.get("assignedOperatorName"))
            .status("IDLE")
            .build());
        return ResponseEntity.ok(ring);
    }

    @PostMapping("/{tournamentId}/event-configs")
    public ResponseEntity<EventConfig> createEventConfig(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        JsonNode rules = objectMapper.valueToTree(body.getOrDefault("rulesJson", Map.of()));
        EventConfig cfg = eventConfigRepository.save(EventConfig.builder()
            .orgId(orgId)
            .code((String) body.get("code"))
            .name((String) body.get("name"))
            .scoringEngineType((String) body.get("scoringEngineType"))
            .scoreboardTemplate((String) body.get("scoreboardTemplate"))
            .rulesJson(rules)
            .build());
        return ResponseEntity.ok(cfg);
    }

    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/assign-ring")
    public ResponseEntity<DivisionRun> assignDivisionToRing(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        DivisionRun div = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("DivisionRun not found"));
        String ringIdStr = (String) body.get("ringId");
        div.setRingId(ringIdStr != null ? UUID.fromString(ringIdStr) : null);
        if (body.containsKey("sequenceOrder")) {
            div.setSequenceOrder(((Number) body.get("sequenceOrder")).intValue());
        }
        div.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(divisionRunRepository.save(div));
    }

    @PostMapping("/{tournamentId}/divisions/{divisionRunId}/event-config")
    public ResponseEntity<DivisionRun> assignEventConfigToDivision(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, String> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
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
        return ResponseEntity.ok(divisionRunRepository.save(div));
    }

    @PutMapping("/{tournamentId}/terminology")
    public ResponseEntity<Tournament> updateTerminology(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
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
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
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
