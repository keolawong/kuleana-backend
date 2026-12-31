package com.kahua.registration.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Non-blocking HTTP emitter for tracker-service v2 internal ingest endpoints.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Process hops route to {@code POST /api/internal/ingest/events}.</li>
 *   <li>Audit-only events route to {@code POST /api/internal/ingest/audit}.</li>
 *   <li>Authenticates via {@code X-Internal-Service-Key} and {@code X-Org-Id}.</li>
 *   <li>Never throws or rolls back the calling intake transaction if tracker-service is unreachable or disabled.</li>
 *   <li>Strips raw PII before transmission; callers must pass opaque IDs and structural deltas only.</li>
 * </ul>
 */
@Slf4j
@Service
public class TrackerEventClient {

    public static final String PROCESS_FORM_LIFECYCLE = "FORM_LIFECYCLE";
    public static final String PROCESS_REGISTRATION_LIFECYCLE = "REGISTRATION_LIFECYCLE";
    public static final String INGEST_EVENTS_PATH = "/api/internal/ingest/events";
    public static final String INGEST_AUDIT_PATH = "/api/internal/ingest/audit";
    public static final String HEADER_INTERNAL_SERVICE_KEY = "X-Internal-Service-Key";
    public static final String HEADER_ORG_ID = "X-Org-Id";

    private static final Set<String> PII_EXACT_KEYS = Set.of(
            "password", "passwd", "pwd", "secret", "client_secret", "clientsecret",
            "token", "access_token", "accesstoken", "refresh_token", "refreshtoken",
            "api_key", "apikey", "authorization", "cookie", "set-cookie",
            "ssn", "social_security", "socialsecurity", "tax_id", "taxid",
            "email", "email_address", "emailaddress",
            "phone", "phone_number", "phonenumber", "mobile",
            "credit_card", "creditcard", "card_number", "cardnumber", "cvv", "cvc",
            "bank_account", "bankaccount", "routing_number", "routingnumber",
            "dob", "date_of_birth", "dateofbirth", "address",
            "firstname", "first_name", "lastname", "last_name", "fullname", "full_name", "name",
            "guardian", "minor", "signature", "signaturedata", "signature_data",
            "esign", "emergencycontact", "emergency_contact", "notes", "reviewernote",
            "answers", "participantprofile", "participant_profile", "adminfields", "adminfieldsjson",
            "admin_fields_json", "ipaddress", "ip_address", "useragent", "user_agent", "signername"
    );

    private static final Executor DEFAULT_ASYNC_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "intake-tracker-emitter");
        t.setDaemon(true);
        return t;
    });

    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
    private final Executor executor;

    @Value("${kahua.tracker.base-url:${TRACKER_BASE_URL:http://tracker-service:8082}}")
    private String trackerBaseUrl;

    @Value("${kahua.tracker.internal-service-key:${INTERNAL_SERVICE_KEY:${security.internal-task-api-key:}}}")
    private String internalServiceKey;

    @Value("${kahua.tracker.enabled:${TRACKER_ENABLED:true}}")
    private boolean enabled;

    @Autowired
    public TrackerEventClient(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this(restClientBuilder, objectMapper, DEFAULT_ASYNC_EXECUTOR);
    }

    public TrackerEventClient(RestClient.Builder restClientBuilder, ObjectMapper objectMapper, Executor executor) {
        this.restClientBuilder = restClientBuilder;
        this.objectMapper = objectMapper;
        this.executor = executor != null ? executor : DEFAULT_ASYNC_EXECUTOR;
    }

    public void configure(String trackerBaseUrl, String internalServiceKey, boolean enabled) {
        this.trackerBaseUrl = trackerBaseUrl;
        this.internalServiceKey = internalServiceKey;
        this.enabled = enabled;
    }

    public void emitProcessHop(
            UUID orgId,
            String idempotencyKey,
            String processDefCode,
            String externalId,
            String stepKey,
            String action,
            String status,
            String ownerId,
            String handoffTo,
            OffsetDateTime occurredAt,
            JsonNode payload) {
        emitProcessHop(orgId, idempotencyKey, processDefCode, externalId,
                null, null,
                stepKey, action, status, ownerId, handoffTo, occurredAt, payload);
    }

    public void emitProcessHop(
            UUID orgId,
            String idempotencyKey,
            String processDefCode,
            String externalId,
            String parentProcessDefCode,
            String parentExternalId,
            String stepKey,
            String action,
            String status,
            String ownerId,
            String handoffTo,
            OffsetDateTime occurredAt,
            JsonNode payload) {
        if (!shouldEmit(orgId, idempotencyKey, processDefCode)) {
            return;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("idempotencyKey", idempotencyKey);
            body.put("processDefCode", processDefCode);
            if (externalId != null && !externalId.isBlank()) {
                body.put("externalId", externalId);
            }
            if (parentProcessDefCode != null && !parentProcessDefCode.isBlank()) {
                body.put("parentProcessDefCode", parentProcessDefCode);
            }
            if (parentExternalId != null && !parentExternalId.isBlank()) {
                body.put("parentExternalId", parentExternalId);
            }
            if (stepKey != null && !stepKey.isBlank()) {
                body.put("stepKey", stepKey);
            }
            body.put("action", action != null && !action.isBlank() ? action : "ADVANCE");
            if (status != null && !status.isBlank()) {
                body.put("status", status);
            }
            if (ownerId != null && !ownerId.isBlank()) {
                body.put("ownerId", ownerId);
            }
            if (handoffTo != null && !handoffTo.isBlank()) {
                body.put("handoffTo", handoffTo);
            }
            OffsetDateTime ts = occurredAt != null ? occurredAt : OffsetDateTime.now();
            body.put("occurredAt", ts.toString());
            body.set("payload", sanitizeNode(payload));

            String json = objectMapper.writeValueAsString(body);
            dispatchAsync(INGEST_EVENTS_PATH, orgId, json, "process hop " + stepKey + " (" + idempotencyKey + ")");
        } catch (Exception ex) {
            log.warn("Failed to prepare tracker process hop {} for org {}: {}", stepKey, orgId, ex.getMessage());
        }
    }

    public void emitAuditEvent(
            UUID orgId,
            String idempotencyKey,
            String action,
            String entityType,
            String entityId,
            String actorId,
            String actorType,
            List<String> actorRoles,
            String outcome,
            String reasonCode,
            String correlationId,
            JsonNode before,
            JsonNode after,
            JsonNode metadata,
            OffsetDateTime occurredAt) {
        if (!shouldEmit(orgId, idempotencyKey, action)) {
            return;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("idempotencyKey", idempotencyKey);
            body.put("action", action);
            body.put("entityType", entityType != null ? entityType : "UNKNOWN");
            if (entityId != null && !entityId.isBlank()) {
                body.put("entityId", entityId);
            }
            body.put("actorId", actorId != null && !actorId.isBlank() ? actorId : "intake-service");
            body.put("actorType", actorType != null && !actorType.isBlank() ? actorType : "SYSTEM");
            ArrayNode rolesArr = body.putArray("actorRoles");
            if (actorRoles != null) {
                actorRoles.stream().filter(Objects::nonNull).forEach(rolesArr::add);
            }
            body.put("outcome", outcome != null && !outcome.isBlank() ? outcome : "SUCCESS");
            if (reasonCode != null && !reasonCode.isBlank()) {
                body.put("reasonCode", reasonCode);
            }
            if (correlationId != null && !correlationId.isBlank()) {
                body.put("correlationId", correlationId);
            }
            if (before != null && !before.isNull()) {
                body.set("before", sanitizeNode(before));
            }
            if (after != null && !after.isNull()) {
                body.set("after", sanitizeNode(after));
            }
            if (metadata != null && !metadata.isNull()) {
                body.set("metadata", sanitizeNode(metadata));
            }
            OffsetDateTime ts = occurredAt != null ? occurredAt : OffsetDateTime.now();
            body.put("occurredAt", ts.toString());

            String json = objectMapper.writeValueAsString(body);
            dispatchAsync(INGEST_AUDIT_PATH, orgId, json, "audit event " + action + " (" + idempotencyKey + ")");
        } catch (Exception ex) {
            log.warn("Failed to prepare tracker audit event {} for org {}: {}", action, orgId, ex.getMessage());
        }
    }

    public ObjectNode buildCanonicalPayload(
            String actorId,
            String actorType,
            List<String> actorRoles,
            String entityType,
            String entityId,
            String summary,
            OffsetDateTime occurredAt,
            Collection<String> changedFields,
            JsonNode before,
            JsonNode after,
            String reasonCode,
            String correlationId,
            String referenceId,
            Map<String, Object> extraWhatFields) {
        ObjectNode root = objectMapper.createObjectNode();

        ObjectNode who = root.putObject("who");
        who.put("actorId", actorId != null && !actorId.isBlank() ? actorId : "intake-service");
        who.put("actorType", actorType != null && !actorType.isBlank() ? actorType : "SYSTEM");
        ArrayNode roles = who.putArray("actorRoles");
        if (actorRoles != null) {
            actorRoles.stream().filter(Objects::nonNull).forEach(roles::add);
        }

        ObjectNode what = root.putObject("what");
        what.put("sourceService", "intake-service");
        what.put("entityType", entityType != null ? entityType : "REGISTRATION_SUBMISSION");
        if (entityId != null && !entityId.isBlank()) {
            what.put("entityId", entityId);
        }
        if (summary != null && !summary.isBlank()) {
            what.put("summary", summary);
        }
        if (extraWhatFields != null) {
            for (Map.Entry<String, Object> entry : extraWhatFields.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || isPiiKey(entry.getKey())) {
                    continue;
                }
                Object val = entry.getValue();
                if (val instanceof String s) {
                    what.put(entry.getKey(), s);
                } else if (val instanceof Integer i) {
                    what.put(entry.getKey(), i);
                } else if (val instanceof Long l) {
                    what.put(entry.getKey(), l);
                } else if (val instanceof Boolean b) {
                    what.put(entry.getKey(), b);
                } else {
                    what.set(entry.getKey(), sanitizeNode(objectMapper.valueToTree(val)));
                }
            }
        }

        ObjectNode when = root.putObject("when");
        when.put("occurredAt", (occurredAt != null ? occurredAt : OffsetDateTime.now()).toString());

        ObjectNode delta = root.putObject("delta");
        ArrayNode changedArr = delta.putArray("changedFields");
        if (changedFields != null) {
            changedFields.stream().filter(Objects::nonNull).forEach(changedArr::add);
        }
        if (before != null && !before.isNull()) {
            delta.set("before", sanitizeNode(before));
        }
        if (after != null && !after.isNull()) {
            delta.set("after", sanitizeNode(after));
        }

        ObjectNode why = root.putObject("why");
        if (reasonCode != null && !reasonCode.isBlank()) {
            why.put("reasonCode", reasonCode);
        }
        if (correlationId != null && !correlationId.isBlank()) {
            why.put("correlationId", correlationId);
        }
        if (referenceId != null && !referenceId.isBlank()) {
            why.put("referenceId", referenceId);
        }

        return root;
    }

    public JsonNode sanitizeNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return objectMapper.createObjectNode();
        }
        return scrubRecursive(node);
    }

    private JsonNode scrubRecursive(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode out = objectMapper.createObjectNode();
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                String key = entry.getKey();
                if (key == null || isPiiKey(key)) {
                    continue;
                }
                out.set(key, scrubRecursive(entry.getValue()));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = objectMapper.createArrayNode();
            for (JsonNode child : node) {
                out.add(scrubRecursive(child));
            }
            return out;
        }
        return node;
    }

    static boolean isPiiKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        if (PII_EXACT_KEYS.contains(lower)) {
            return true;
        }
        return lower.contains("password")
                || lower.contains("secret")
                || lower.contains("token")
                || lower.contains("apikey")
                || lower.contains("api_key")
                || lower.contains("email")
                || lower.contains("phone")
                || lower.contains("signature")
                || lower.contains("guardian");
    }

    public static String formHopIdempotencyKey(UUID formId, String stepKey, String discriminator) {
        String disc = (discriminator != null && !discriminator.isBlank()) ? discriminator : UUID.randomUUID().toString();
        return "intake:form:" + formId + ":" + stepKey + ":" + disc;
    }

    public static String registrationHopIdempotencyKey(UUID submissionId, String stepKey, String discriminator) {
        String disc = (discriminator != null && !discriminator.isBlank()) ? discriminator : UUID.randomUUID().toString();
        return "intake:registration:" + submissionId + ":" + stepKey + ":" + disc;
    }

    public static String auditIdempotencyKey(String entityType, String entityId, String action, String eventId) {
        String eid = (entityId != null && !entityId.isBlank()) ? entityId : "none";
        String ev = (eventId != null && !eventId.isBlank()) ? eventId : UUID.randomUUID().toString();
        return "intake:audit:" + entityType + ":" + eid + ":" + action + ":" + ev;
    }

    private boolean shouldEmit(UUID orgId, String idempotencyKey, String code) {
        if (!enabled) {
            return false;
        }
        if (trackerBaseUrl == null || trackerBaseUrl.isBlank()) {
            return false;
        }
        if (orgId == null || idempotencyKey == null || idempotencyKey.isBlank() || code == null || code.isBlank()) {
            return false;
        }
        return true;
    }

    private void dispatchAsync(String path, UUID orgId, String jsonBody, String description) {
        try {
            executor.execute(() -> {
                try {
                    RestClient client = restClientBuilder.baseUrl(trackerBaseUrl).build();
                    RestClient.RequestBodySpec spec = client.post()
                            .uri(path)
                            .contentType(MediaType.APPLICATION_JSON)
                            .header(HEADER_ORG_ID, orgId.toString());
                    if (internalServiceKey != null && !internalServiceKey.isBlank()) {
                        spec = spec.header(HEADER_INTERNAL_SERVICE_KEY, internalServiceKey);
                    }
                    spec.body(jsonBody)
                            .retrieve()
                            .toBodilessEntity();
                } catch (Exception ex) {
                    log.warn("Non-blocking tracker emit failed for {} (org {}): {}", description, orgId, ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.warn("Failed to schedule async tracker emit for {} (org {}): {}", description, orgId, ex.getMessage());
        }
    }
}
