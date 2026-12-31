package com.kahua.tournament.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Non-blocking client emitting canonical, zero-PII lifecycle and audit events from
 * ringside-service to tracker-service ({@code POST /api/internal/ingest/events} and
 * {@code POST /api/internal/ingest/audit}).
 *
 * <p>High-frequency scoring taps stay strictly local in {@code tournament.score_events}.
 * Any HTTP/connectivity failure is logged and swallowed so tournament transactions
 * never fail or roll back when tracker-service is unreachable.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TrackerEventClient {

    public static final String HEADER_INTERNAL_SERVICE_KEY = "X-Internal-Service-Key";
    public static final String HEADER_ORG_ID = "X-Org-Id";
    public static final String SOURCE_SERVICE = "ringside-service";

    public static final String PROC_TOURNAMENT = "TOURNAMENT_LIFECYCLE";
    public static final String PROC_DIVISION = "DIVISION_LIFECYCLE";
    public static final String PROC_BRACKET = "BRACKET_LIFECYCLE";
    public static final String PROC_MATCH = "MATCH_LIFECYCLE";

    public static final String ENTITY_TOURNAMENT_SETUP = "TOURNAMENT_SETUP";
    public static final String ENTITY_TOURNAMENT_RULES = "TOURNAMENT_RULES";

    private static final Set<String> NON_BRACKET_TYPES = Set.of(
        "INDIVIDUAL_HEAT", "ATTEMPT_RATIO", "GROUP", "ROUND_ROBIN", "ONE_AT_A_TIME"
    );

    private static final Set<String> FORBIDDEN_PII_KEYS = Set.of(
        "firstname", "lastname", "fullname", "displayname", "publicdisplayname",
        "name", "email", "emailaddress", "phone", "phonenumber", "mobile",
        "dob", "dateofbirth", "address", "guardian", "minor",
        "signature", "esign", "emergencycontact", "notes", "note"
    );

    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;

    @Value("${tracker.base-url:http://tracker-service:8082}")
    private String trackerBaseUrl;

    @Value("${tracker.enabled:true}")
    private boolean enabled;

    @Value("${security.internal.service-key:${security.internal-task-api-key:}}")
    private String internalServiceKey;

    public record IngestEventItem(
        String idempotencyKey,
        String processDefCode,
        String externalId,
        UUID parentProcessId,
        UUID parentHopId,
        String stepKey,
        String action,
        String status,
        String ownerId,
        String handoffTo,
        OffsetDateTime occurredAt,
        JsonNode payload,
        String parentProcessDefCode,
        String parentExternalId
    ) {}

    public record AuditIngestRequest(
        String idempotencyKey,
        String action,
        String entityType,
        String entityId,
        String actorId,
        String actorType,
        List<String> actorRoles,
        UUID processId,
        UUID rootProcessId,
        UUID parentProcessId,
        UUID hopId,
        String correlationId,
        String requestId,
        String reasonCode,
        UUID controlId,
        String outcome,
        JsonNode before,
        JsonNode after
    ) {}

    public static boolean isBracketRun(String bracketType) {
        if (bracketType == null || bracketType.isBlank()) {
            return true;
        }
        return !NON_BRACKET_TYPES.contains(bracketType.trim().toUpperCase(Locale.ROOT));
    }

    // -------------------------------------------------------------------------
    // 0. TOURNAMENT_LIFECYCLE (depth = 0, externalId = tournamentId)
    // -------------------------------------------------------------------------

    public void emitTournamentHop(
        UUID orgId,
        UUID tournamentId,
        String stepKey,
        String action,
        String status,
        String actorId,
        String actorType,
        List<String> actorRoles,
        String reasonCode,
        String summary,
        String versionOrRef,
        Map<String, Object> before,
        Map<String, Object> after
    ) {
        if (orgId == null || tournamentId == null || stepKey == null || stepKey.isBlank()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String extId = tournamentId.toString();
        String disc = normalizeDiscriminator(versionOrRef, now);
        String idempotencyKey = String.format("%s:tournament:%s:%s:%s", "ringside", extId, stepKey, disc);

        ObjectNode payload = buildCanonicalPayload(
            actorId, actorType, actorRoles,
            "TOURNAMENT", extId, summary,
            now, before, after,
            reasonCode, null, versionOrRef
        );

        IngestEventItem item = new IngestEventItem(
            idempotencyKey,
            PROC_TOURNAMENT,
            extId,
            null,
            null,
            stepKey,
            action != null ? action : "ADVANCE",
            status,
            sanitizeOpaqueId(actorId),
            null,
            now,
            payload,
            null,
            null
        );
        postEvent(orgId, item);
    }

    // -------------------------------------------------------------------------
    // 1. DIVISION_LIFECYCLE (depth = 1 under TOURNAMENT_LIFECYCLE, or depth = 0 if tournamentId == null)
    // -------------------------------------------------------------------------

    public void emitDivisionHop(
        UUID orgId,
        UUID divisionId,
        String stepKey,
        String action,
        String status,
        String actorId,
        String actorType,
        List<String> actorRoles,
        String reasonCode,
        String summary,
        String versionOrRef,
        Map<String, Object> before,
        Map<String, Object> after
    ) {
        emitDivisionHop(
            orgId, null, divisionId,
            stepKey, action, status,
            actorId, actorType, actorRoles,
            reasonCode, summary, versionOrRef,
            before, after
        );
    }

    public void emitDivisionHop(
        UUID orgId,
        UUID tournamentId,
        UUID divisionId,
        String stepKey,
        String action,
        String status,
        String actorId,
        String actorType,
        List<String> actorRoles,
        String reasonCode,
        String summary,
        String versionOrRef,
        Map<String, Object> before,
        Map<String, Object> after
    ) {
        if (orgId == null || divisionId == null || stepKey == null || stepKey.isBlank()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String extId = divisionId.toString();
        String parentCode = tournamentId != null ? PROC_TOURNAMENT : null;
        String parentExtId = tournamentId != null ? tournamentId.toString() : null;
        String disc = normalizeDiscriminator(versionOrRef, now);
        String idempotencyKey = String.format("%s:division:%s:%s:%s", "ringside", extId, stepKey, disc);

        ObjectNode payload = buildCanonicalPayload(
            actorId, actorType, actorRoles,
            "DIVISION", extId, summary,
            now, before, after,
            reasonCode, null, parentExtId != null ? parentExtId : versionOrRef
        );

        IngestEventItem item = new IngestEventItem(
            idempotencyKey,
            PROC_DIVISION,
            extId,
            null,
            null,
            stepKey,
            action != null ? action : "ADVANCE",
            status,
            sanitizeOpaqueId(actorId),
            null,
            now,
            payload,
            parentCode,
            parentExtId
        );
        postEvent(orgId, item);
    }

    // -------------------------------------------------------------------------
    // 2. BRACKET_LIFECYCLE (depth = 1, parent = DIVISION_LIFECYCLE / divisionId)
    // -------------------------------------------------------------------------

    public void emitBracketHop(
        UUID orgId,
        UUID divisionId,
        UUID bracketId,
        String stepKey,
        String action,
        String status,
        String actorId,
        String actorType,
        List<String> actorRoles,
        String reasonCode,
        String summary,
        String versionOrRef,
        Map<String, Object> before,
        Map<String, Object> after
    ) {
        if (orgId == null || bracketId == null || stepKey == null || stepKey.isBlank()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String extId = bracketId.toString();
        String parentExtId = (divisionId != null ? divisionId : bracketId).toString();
        String disc = normalizeDiscriminator(versionOrRef, now);
        String idempotencyKey = String.format("%s:bracket:%s:%s:%s", "ringside", extId, stepKey, disc);

        ObjectNode payload = buildCanonicalPayload(
            actorId, actorType, actorRoles,
            "BRACKET", extId, summary,
            now, before, after,
            reasonCode, null, parentExtId
        );

        IngestEventItem item = new IngestEventItem(
            idempotencyKey,
            PROC_BRACKET,
            extId,
            null,
            null,
            stepKey,
            action != null ? action : "ADVANCE",
            status,
            sanitizeOpaqueId(actorId),
            null,
            now,
            payload,
            PROC_DIVISION,
            parentExtId
        );
        postEvent(orgId, item);
    }

    // -------------------------------------------------------------------------
    // 3. MATCH_LIFECYCLE (depth = 2 under BRACKET_LIFECYCLE, or depth = 1 under DIVISION_LIFECYCLE)
    // -------------------------------------------------------------------------

    public void emitMatchHop(
        UUID orgId,
        UUID divisionId,
        UUID bracketId,
        boolean bracketRun,
        UUID matchId,
        String stepKey,
        String action,
        String status,
        String actorId,
        String actorType,
        List<String> actorRoles,
        String reasonCode,
        String summary,
        String versionOrRef,
        Map<String, Object> before,
        Map<String, Object> after
    ) {
        if (orgId == null || matchId == null || stepKey == null || stepKey.isBlank()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String extId = matchId.toString();
        String parentCode;
        String parentExtId;
        if (bracketRun && bracketId != null) {
            parentCode = PROC_BRACKET;
            parentExtId = bracketId.toString();
        } else {
            parentCode = PROC_DIVISION;
            UUID fallbackParent = divisionId != null ? divisionId : (bracketId != null ? bracketId : matchId);
            parentExtId = fallbackParent.toString();
        }

        String disc = normalizeDiscriminator(versionOrRef, now);
        String idempotencyKey = String.format("%s:match:%s:%s:%s", "ringside", extId, stepKey, disc);

        ObjectNode payload = buildCanonicalPayload(
            actorId, actorType, actorRoles,
            "MATCH", extId, summary,
            now, before, after,
            reasonCode, null, parentExtId
        );

        IngestEventItem item = new IngestEventItem(
            idempotencyKey,
            PROC_MATCH,
            extId,
            null,
            null,
            stepKey,
            action != null ? action : "ADVANCE",
            status,
            sanitizeOpaqueId(actorId),
            null,
            now,
            payload,
            parentCode,
            parentExtId
        );
        postEvent(orgId, item);
    }

    // -------------------------------------------------------------------------
    // 4. Audit-Only Events (POST /api/internal/ingest/audit)
    // -------------------------------------------------------------------------

    public void emitAudit(
        UUID orgId,
        String action,
        String entityType,
        String entityId,
        String actorId,
        String actorType,
        List<String> actorRoles,
        String reasonCode,
        String versionOrRef,
        Map<String, Object> before,
        Map<String, Object> after
    ) {
        if (orgId == null || action == null || action.isBlank() || entityType == null || entityId == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String disc = normalizeDiscriminator(versionOrRef, now);
        String idempotencyKey = String.format("%s:audit:%s:%s:%s:%s",
            "ringside",
            entityType.toLowerCase(Locale.ROOT),
            entityId,
            action,
            disc
        );

        ObjectNode beforeNode = sanitizeMap(before);
        ObjectNode afterNode = sanitizeMap(after);

        AuditIngestRequest req = new AuditIngestRequest(
            idempotencyKey,
            action,
            entityType,
            entityId,
            sanitizeOpaqueId(actorId),
            actorType != null && !actorType.isBlank() ? actorType : "SERVICE",
            actorRoles != null && !actorRoles.isEmpty() ? actorRoles : List.of("SERVICE"),
            null,
            null,
            null,
            null,
            null,
            null,
            reasonCode,
            null,
            "ALLOWED",
            beforeNode,
            afterNode
        );
        postAudit(orgId, req);
    }

    // -------------------------------------------------------------------------
    // HTTP Transport (Strictly Non-Blocking / Fail-Open)
    // -------------------------------------------------------------------------

    void postEvent(UUID orgId, IngestEventItem item) {
        if (!enabled) {
            return;
        }
        if (internalServiceKey == null || internalServiceKey.isBlank()) {
            log.debug("Skipping tracker event {} (no internal service key configured)", item.idempotencyKey());
            return;
        }
        try {
            restClientBuilder
                .baseUrl(trackerBaseUrl)
                .build()
                .post()
                .uri("/api/internal/ingest/events")
                .contentType(MediaType.APPLICATION_JSON)
                .header(HEADER_INTERNAL_SERVICE_KEY, internalServiceKey)
                .header(HEADER_ORG_ID, orgId.toString())
                .body(item)
                .retrieve()
                .toBodilessEntity();
        } catch (Exception e) {
            log.warn("Failed to emit tracker event {} ({}/{}): {}",
                item.idempotencyKey(), item.processDefCode(), item.stepKey(), e.getMessage());
        }
    }

    void postAudit(UUID orgId, AuditIngestRequest request) {
        if (!enabled) {
            return;
        }
        if (internalServiceKey == null || internalServiceKey.isBlank()) {
            log.debug("Skipping tracker audit {} (no internal service key configured)", request.idempotencyKey());
            return;
        }
        try {
            restClientBuilder
                .baseUrl(trackerBaseUrl)
                .build()
                .post()
                .uri("/api/internal/ingest/audit")
                .contentType(MediaType.APPLICATION_JSON)
                .header(HEADER_INTERNAL_SERVICE_KEY, internalServiceKey)
                .header(HEADER_ORG_ID, orgId.toString())
                .body(request)
                .retrieve()
                .toBodilessEntity();
        } catch (Exception e) {
            log.warn("Failed to emit tracker audit {} ({}/{}): {}",
                request.idempotencyKey(), request.entityType(), request.action(), e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Canonical Who / What / When / Delta / Why Payload + Zero-PII Sanitizer
    // -------------------------------------------------------------------------

    ObjectNode buildCanonicalPayload(
        String actorId,
        String actorType,
        List<String> actorRoles,
        String entityType,
        String entityId,
        String summary,
        OffsetDateTime occurredAt,
        Map<String, Object> before,
        Map<String, Object> after,
        String reasonCode,
        String correlationId,
        String referenceId
    ) {
        ObjectNode root = objectMapper.createObjectNode();

        ObjectNode who = root.putObject("who");
        who.put("actorId", sanitizeOpaqueId(actorId));
        who.put("actorType", actorType != null && !actorType.isBlank() ? actorType : "SERVICE");
        ArrayNode roles = who.putArray("actorRoles");
        if (actorRoles != null && !actorRoles.isEmpty()) {
            for (String r : actorRoles) {
                if (r != null && !r.isBlank()) roles.add(r);
            }
        } else {
            roles.add("SERVICE");
        }

        ObjectNode what = root.putObject("what");
        what.put("sourceService", SOURCE_SERVICE);
        what.put("entityType", entityType);
        what.put("entityId", entityId);
        what.put("summary", summary != null && !summary.isBlank() ? summary : entityType + " event");

        ObjectNode when = root.putObject("when");
        when.put("occurredAt", occurredAt.toString());

        ObjectNode beforeNode = sanitizeMap(before);
        ObjectNode afterNode = sanitizeMap(after);
        ObjectNode delta = root.putObject("delta");
        ArrayNode changedFields = delta.putArray("changedFields");
        if (afterNode != null) {
            afterNode.propertyNames().forEach(changedFields::add);
        }
        delta.set("before", beforeNode != null ? beforeNode : objectMapper.createObjectNode());
        delta.set("after", afterNode != null ? afterNode : objectMapper.createObjectNode());

        ObjectNode why = root.putObject("why");
        why.put("reasonCode", reasonCode != null && !reasonCode.isBlank() ? reasonCode : "LIFECYCLE_TRANSITION");
        if (correlationId != null && !correlationId.isBlank()) {
            why.put("correlationId", correlationId);
        }
        if (referenceId != null && !referenceId.isBlank()) {
            why.put("referenceId", referenceId);
        }

        return root;
    }

    private ObjectNode sanitizeMap(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        ObjectNode node = objectMapper.createObjectNode();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String key = entry.getKey();
            if (key == null || isForbiddenPiiKey(key)) {
                continue;
            }
            Object val = entry.getValue();
            if (val == null) {
                node.putNull(key);
            } else if (val instanceof Number n) {
                if (n instanceof Integer i) node.put(key, i);
                else if (n instanceof Long l) node.put(key, l);
                else if (n instanceof Double d) node.put(key, d);
                else node.put(key, n.toString());
            } else if (val instanceof Boolean b) {
                node.put(key, b);
            } else if (val instanceof UUID u) {
                node.put(key, u.toString());
            } else {
                node.put(key, val.toString());
            }
        }
        return node;
    }

    private static boolean isForbiddenPiiKey(String key) {
        String normalized = key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
        if (FORBIDDEN_PII_KEYS.contains(normalized)) {
            return true;
        }
        return normalized.contains("email")
            || normalized.contains("phone")
            || normalized.contains("firstname")
            || normalized.contains("lastname")
            || normalized.contains("fullname")
            || normalized.contains("password")
            || normalized.contains("secret")
            || normalized.contains("token")
            || normalized.contains("signature")
            || normalized.contains("dob");
    }

    private static String sanitizeOpaqueId(String actorId) {
        if (actorId == null || actorId.isBlank()) {
            return SOURCE_SERVICE;
        }
        String trimmed = actorId.trim();
        if (trimmed.contains("@")) {
            // Never emit raw email addresses as actorId
            return SOURCE_SERVICE;
        }
        return trimmed;
    }

    private static String normalizeDiscriminator(String versionOrRef, OffsetDateTime fallback) {
        if (versionOrRef != null && !versionOrRef.isBlank()) {
            return versionOrRef.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        }
        return String.valueOf(fallback.toInstant().toEpochMilli());
    }
}
