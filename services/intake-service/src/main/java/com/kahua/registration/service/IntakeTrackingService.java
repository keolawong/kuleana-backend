package com.kahua.registration.service;

import com.kahua.registration.dto.*;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.RegistrationFormRepository;
import com.kahua.registration.repository.RegistrationSubmissionRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Intake tracking facade migrated off local {@code registration.registration_tracking_events} writes.
 *
 * <p>Per Tracker Event Policy v1.0.0 (§4.3):
 * <ul>
 *   <li>All authoritative lifecycle hops and audit events route non-blockingly to {@code tracker-service}.</li>
 *   <li>Local writes to {@code registration.registration_tracking_events} are retired.</li>
 *   <li>Unsubmitted wizard drafts, autosaves, validation errors, and reads are explicitly skipped.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IntakeTrackingService {

    public static final int MAX_BATCH_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 200;
    public static final int RATE_LIMIT_EVENTS_PER_MINUTE = 120;
    private static final long RATE_WINDOW_MS = 60_000L;

    public static final Set<String> PUBLIC_CLIENT_EVENTS = Set.of(
            "form.viewed",
            "form.closed_or_countdown_viewed",
            "wizard.step_entered",
            "wizard.step_completed",
            "wizard.step_abandoned",
            "validation.error",
            "selection.added",
            "selection.removed",
            "quote.requested",
            "quote.received",
            "waiver.viewed",
            "waiver.signed",
            "waiver.declined",
            "guardian.attested",
            "minor.blocked",
            "submission.failed",
            "kiosk.reset",
            "registration.cancel_requested",
            "registration.cancel_undone",
            "my_registrations.viewed"
    );

    public static final Set<String> ADMIN_CLIENT_EVENTS = Set.of(
            "builder.tab_viewed",
            "preview.opened",
            "share_link.copied",
            "role_link.copied",
            "publish.checklist_failed",
            "dirty.discarded",
            "submission.viewed",
            "question.added",
            "question.duplicated",
            "question.reordered",
            "question.deleted",
            "layout.saved",
            "section.reordered",
            "content_block.added",
            "content_block.removed",
            "division.bulk_added",
            "medical_release.starter_loaded"
    );

    private static final Set<String> FORM_LIFECYCLE_EVENTS = Set.of(
            "form.created",
            "form.draft_saved",
            "form.basics_updated",
            "form.version_stamped",
            "form.published",
            "form.archived",
            "form.closed"
    );

    private static final Set<String> PRICING_CONFIG_EVENTS = Set.of(
            "sub_operation.created", "sub_operation.updated", "sub_operation.deleted",
            "fee.created", "fee.updated", "fee.deleted",
            "merchandise.created", "merchandise.updated", "merchandise.deleted",
            "tax_config.updated", "quota.upserted",
            "role.created", "role.updated", "role.deleted",
            "user_roles.set",
            "role_link.created", "role_link.updated", "role_link.deleted"
    );

    private static final Set<String> ADMIN_ROLE_NAMES = Set.of(
            "ROLE_ADMIN", "ROLE_SUPERADMIN", "ROLE_SUPER_ADMIN", "ROLE_OWNER",
            "ROLE_ORG_ADMIN", "ROLE_KULE_SUPER_ADMIN", "APP_INTAKE_ORG_ADMIN", "APP_INTAKE_MANAGER",
            "ADMIN", "SUPERADMIN", "SUPER_ADMIN", "OWNER"
    );

    private static final Set<String> PII_KEYS_LOWER = Set.of(
            "email",
            "phone",
            "dob",
            "dateofbirth",
            "date_of_birth",
            "signaturedata",
            "signature_data",
            "answers",
            "participantprofile",
            "participant_profile"
    );

    private final RegistrationFormRepository formRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final TrackerEventClient trackerEventClient;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<String, Deque<Long>> rateLimitBuckets = new ConcurrentHashMap<>();

    public void recordServerEvent(
            UUID orgId,
            UUID formId,
            UUID formVersionId,
            UUID submissionId,
            TrackingCategory category,
            String eventType,
            String entityType,
            String entityId,
            String actorUserId,
            String actorRole,
            JsonNode beforeJson,
            JsonNode afterJson,
            JsonNode metadataJson) {
        try {
            if (orgId == null || eventType == null || eventType.isBlank()) {
                return;
            }
            String normalizedType = eventType.trim();

            String resolvedActorUserId = actorUserId;
            String resolvedActorRole = actorRole;
            if (resolvedActorUserId == null || resolvedActorRole == null) {
                Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
                    if (resolvedActorUserId == null) {
                        resolvedActorUserId = auth.getName();
                    }
                    if (resolvedActorRole == null) {
                        resolvedActorRole = resolveActorRole(auth);
                    }
                }
            }
            String actorId = resolvedActorUserId != null && !resolvedActorUserId.isBlank()
                    ? resolvedActorUserId
                    : "intake-service";
            String actorType = "SYSTEM".equalsIgnoreCase(resolvedActorRole) ? "SYSTEM" : "USER";
            List<String> actorRoles = resolvedActorRole != null && !resolvedActorRole.isBlank()
                    ? List.of(resolvedActorRole)
                    : List.of("SYSTEM");
            OffsetDateTime now = OffsetDateTime.now();

            // Emit FORM_LIFECYCLE (depth = 0) process hops when formId is present
            if (formId != null) {
                if ("form.published".equals(normalizedType)) {
                    emitFormLifecycleHop(orgId, formId, formVersionId, "PUBLISHED", "ADVANCE", null,
                            normalizedType, actorId, actorType, actorRoles, beforeJson, afterJson, metadataJson, now);
                } else if ("agreement.created".equals(normalizedType) || "medical_release.saved".equals(normalizedType)) {
                    emitFormLifecycleHop(orgId, formId, formVersionId, "AGREEMENT_UPDATED", "ADVANCE", null,
                            normalizedType, actorId, actorType, actorRoles, beforeJson, afterJson, metadataJson, now);
                } else if (PRICING_CONFIG_EVENTS.contains(normalizedType)) {
                    emitFormLifecycleHop(orgId, formId, formVersionId, "PRICING_UPDATED", "ADVANCE", null,
                            normalizedType, actorId, actorType, actorRoles, beforeJson, afterJson, metadataJson, now);
                } else if (FORM_LIFECYCLE_EVENTS.contains(normalizedType)) {
                    String stepKey = mapFormLifecycleStepKey(normalizedType);
                    if (stepKey != null) {
                        String action = switch (stepKey) {
                            case "CREATED" -> "START";
                            case "ARCHIVED" -> "COMPLETE";
                            default -> "ADVANCE";
                        };
                        String status = "ARCHIVED".equals(stepKey) ? "COMPLETED" : null;
                        emitFormLifecycleHop(orgId, formId, formVersionId, stepKey, action, status,
                                normalizedType, actorId, actorType, actorRoles, beforeJson, afterJson, metadataJson, now);
                    }
                    return;
                }
            }

            // Route audit-only events directly to tracker-service /api/internal/ingest/audit
            if ("form.published".equals(normalizedType)) {
                String targetId = formId != null ? formId.toString() : entityId;
                ObjectNode meta = enrichMetadata(metadataJson, formId, formVersionId, normalizedType);
                trackerEventClient.emitAuditEvent(
                        orgId,
                        TrackerEventClient.auditIdempotencyKey("REGISTRATION_FORM", targetId, "FORM_PUBLISHED", UUID.randomUUID().toString()),
                        "FORM_PUBLISHED",
                        "REGISTRATION_FORM",
                        targetId,
                        actorId,
                        actorType,
                        actorRoles,
                        "SUCCESS",
                        "FORM_PUBLISHED",
                        null,
                        beforeJson,
                        afterJson,
                        meta,
                        now);
                return;
            }

            if ("agreement.created".equals(normalizedType) || "medical_release.saved".equals(normalizedType)) {
                ObjectNode meta = enrichMetadata(metadataJson, formId, formVersionId, normalizedType);
                trackerEventClient.emitAuditEvent(
                        orgId,
                        TrackerEventClient.auditIdempotencyKey("AGREEMENT_TEMPLATE", entityId, "AGREEMENT_VERSIONED", UUID.randomUUID().toString()),
                        "AGREEMENT_VERSIONED",
                        "AGREEMENT_TEMPLATE",
                        entityId,
                        actorId,
                        actorType,
                        actorRoles,
                        "SUCCESS",
                        "AGREEMENT_VERSIONED",
                        null,
                        beforeJson,
                        afterJson,
                        meta,
                        now);
                return;
            }

            if (PRICING_CONFIG_EVENTS.contains(normalizedType)) {
                String targetId = formId != null ? formId.toString() : entityId;
                ObjectNode meta = enrichMetadata(metadataJson, formId, formVersionId, normalizedType);
                trackerEventClient.emitAuditEvent(
                        orgId,
                        TrackerEventClient.auditIdempotencyKey("FORM_PRICING", targetId, "PRICING_CONFIG_SAVED", UUID.randomUUID().toString()),
                        "PRICING_CONFIG_SAVED",
                        "FORM_PRICING",
                        targetId,
                        actorId,
                        actorType,
                        actorRoles,
                        "SUCCESS",
                        normalizedType.toUpperCase(Locale.ROOT).replace('.', '_'),
                        null,
                        beforeJson,
                        afterJson,
                        meta,
                        now);
                return;
            }

            // Route remaining registration lifecycle hops (depth = 1 under FORM_LIFECYCLE)
            if (submissionId != null) {
                String stepKey = mapLifecycleStepKey(normalizedType);
                if (stepKey != null) {
                    String action = switch (stepKey) {
                        case "DRAFT_SAVED", "SUBMITTED" -> "START";
                        case "CANCELLED" -> "CANCEL";
                        default -> "ADVANCE";
                    };
                    Map<String, Object> extraWhat = new LinkedHashMap<>();
                    if (formId != null) extraWhat.put("formId", formId.toString());
                    if (formVersionId != null) extraWhat.put("formVersionId", formVersionId.toString());
                    if (metadataJson != null && metadataJson.isObject()) {
                        for (Map.Entry<String, JsonNode> entry : metadataJson.properties()) {
                            if (entry.getKey() != null && !TrackerEventClient.isPiiKey(entry.getKey()) && entry.getValue().isValueNode()) {
                                extraWhat.put(entry.getKey(), entry.getValue().asText());
                            }
                        }
                    }
                    ObjectNode payload = trackerEventClient.buildCanonicalPayload(
                            actorId,
                            actorType,
                            actorRoles,
                            "REGISTRATION_SUBMISSION",
                            submissionId.toString(),
                            "Registration " + stepKey.toLowerCase(Locale.ROOT).replace('_', ' '),
                            now,
                            extractChangedFields(beforeJson, afterJson),
                            beforeJson,
                            afterJson,
                            normalizedType.toUpperCase(Locale.ROOT).replace('.', '_'),
                            null,
                            null,
                            extraWhat);
                    String parentDefCode = formId != null ? TrackerEventClient.PROCESS_FORM_LIFECYCLE : null;
                    String parentExternalId = formId != null ? formId.toString() : null;
                    trackerEventClient.emitProcessHop(
                            orgId,
                            TrackerEventClient.registrationHopIdempotencyKey(submissionId, stepKey, UUID.randomUUID().toString()),
                            TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE,
                            submissionId.toString(),
                            parentDefCode,
                            parentExternalId,
                            stepKey,
                            action,
                            "CANCELLED".equals(stepKey) ? "CANCELLED" : null,
                            actorId,
                            null,
                            now,
                            payload);
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to route tracking event '{}' for org {}: {}", eventType, orgId, ex.getMessage());
        }
    }

    public void recordAdminEvent(
            UUID orgId,
            UUID formId,
            UUID formVersionId,
            String eventType,
            String entityType,
            String entityId,
            JsonNode beforeJson,
            JsonNode afterJson,
            JsonNode metadataJson) {
        recordServerEvent(
                orgId,
                formId,
                formVersionId,
                null,
                TrackingCategory.ADMIN_BUILDER,
                eventType,
                entityType,
                entityId,
                null,
                null,
                beforeJson,
                afterJson,
                metadataJson
        );
    }

    /**
     * Validates client tracking batches (allowlist, RBAC, rate limits, PII scrubbing).
     * Local {@code registration.registration_tracking_events} persistence is retired per Tracker Event Policy v1.0.0 (§4.3).
     */
    @Transactional(readOnly = true)
    public TrackingEventBatchResponseDto ingestClientBatch(
            TrackingEventBatchRequestDto request,
            Authentication auth,
            String clientIp) {
        if (request == null || request.getEvents() == null || request.getEvents().isEmpty()) {
            return TrackingEventBatchResponseDto.builder().accepted(0).rejected(0).build();
        }
        if (request.getEvents().size() > MAX_BATCH_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Batch exceeds maximum allowed size of " + MAX_BATCH_SIZE);
        }

        String rateKey = (clientIp != null && !clientIp.isBlank() ? clientIp.trim() : "unknown")
                + ":" + (request.getSessionId() != null ? request.getSessionId().trim() : "nosess");
        checkRateLimit(rateKey, request.getEvents().size());

        boolean isAdminCaller = isAdmin(auth);
        Map<UUID, RegistrationForm> formByIdCache = new HashMap<>();
        Map<String, RegistrationForm> formBySlugCache = new HashMap<>();
        int accepted = 0;
        int rejected = 0;

        for (TrackingEventItemRequestDto item : request.getEvents()) {
            if (item == null || item.getEventType() == null || item.getEventType().isBlank()) {
                rejected++;
                continue;
            }
            String eventType = item.getEventType().trim();
            boolean inPublicAllowlist = PUBLIC_CLIENT_EVENTS.contains(eventType);
            boolean inAdminAllowlist = ADMIN_CLIENT_EVENTS.contains(eventType);

            if (!inPublicAllowlist && !inAdminAllowlist) {
                rejected++;
                continue;
            }

            TrackingCategory resolvedCategory = item.getCategory();
            if (resolvedCategory == null) {
                resolvedCategory = inAdminAllowlist
                        ? (eventType.equals("submission.viewed") ? TrackingCategory.STAFF_REVIEW : TrackingCategory.ADMIN_BUILDER)
                        : TrackingCategory.PUBLIC_WIZARD;
            }

            boolean requiresAdmin = inAdminAllowlist
                    || resolvedCategory == TrackingCategory.ADMIN_BUILDER
                    || resolvedCategory == TrackingCategory.STAFF_REVIEW;
            if (requiresAdmin && !isAdminCaller) {
                rejected++;
                continue;
            }

            RegistrationForm resolvedForm = resolveForm(item, formByIdCache, formBySlugCache);
            UUID orgId = resolvedForm != null ? resolvedForm.getOrgId() : null;

            if (orgId == null && item.getSubmissionId() != null) {
                Optional<RegistrationSubmission> subOpt = submissionRepository.findById(item.getSubmissionId());
                if (subOpt.isPresent()) {
                    orgId = subOpt.get().getOrgId();
                }
            }

            if (orgId == null) {
                rejected++;
                continue;
            }

            // Scrub PII and drop local write (wizard clicks / drafts / views are not persisted to tracker-service)
            scrubPii(item.getMetadata());
            accepted++;
        }

        return TrackingEventBatchResponseDto.builder()
                .accepted(accepted)
                .rejected(rejected)
                .build();
    }

    @Deprecated
    @Transactional(readOnly = true)
    public TrackingActivityPageDto getFormActivity(
            UUID orgId,
            UUID formId,
            TrackingCategory category,
            String eventType,
            String actorUserId,
            String entityType,
            TrackingSource source,
            OffsetDateTime from,
            OffsetDateTime to,
            int page,
            int size) {
        requireFormForOrg(orgId, formId);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return TrackingActivityPageDto.builder()
                .items(List.of())
                .page(safePage)
                .size(safeSize)
                .totalElements(0L)
                .hasMore(false)
                .build();
    }

    @Deprecated
    @Transactional(readOnly = true)
    public TrackingFunnelSummaryDto getFormFunnelSummary(
            UUID orgId,
            UUID formId,
            OffsetDateTime from,
            OffsetDateTime to) {
        requireFormForOrg(orgId, formId);
        return TrackingFunnelSummaryDto.builder()
                .formId(formId)
                .totalViews(0L)
                .totalSubmissions(0L)
                .conversionRate(0.0)
                .steps(List.of())
                .topValidationErrors(List.of())
                .build();
    }

    @Deprecated
    @Transactional(readOnly = true)
    public List<TrackingEventDto> getAdminSubmissionActivity(UUID orgId, UUID submissionId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        if (!submission.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Submission belongs to another organization");
        }
        return List.of();
    }

    @Deprecated
    @Transactional(readOnly = true)
    public List<TrackingEventDto> getMySubmissionActivity(UUID submissionId, String currentUserId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        if (currentUserId == null || !submission.getAccountUserId().equals(currentUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to access this submission");
        }
        return List.of();
    }

    public JsonNode scrubPii(JsonNode node) {
        if (node == null || node.isNull()) {
            return objectMapper.createObjectNode();
        }
        JsonNode scrubbed = scrubNodeRecursive(node);
        return scrubbed != null ? scrubbed : objectMapper.createObjectNode();
    }

    private JsonNode scrubNodeRecursive(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode out = objectMapper.createObjectNode();
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                String key = entry.getKey();
                if (key == null || PII_KEYS_LOWER.contains(key.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                out.set(key, scrubNodeRecursive(entry.getValue()));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = objectMapper.createArrayNode();
            for (JsonNode child : node) {
                out.add(scrubNodeRecursive(child));
            }
            return out;
        }
        return node;
    }

    private ObjectNode enrichMetadata(JsonNode metadataJson, UUID formId, UUID formVersionId, String sourceEventType) {
        ObjectNode out = objectMapper.createObjectNode();
        if (metadataJson != null && metadataJson.isObject()) {
            JsonNode scrubbed = trackerEventClient.sanitizeNode(metadataJson);
            if (scrubbed != null && scrubbed.isObject()) {
                for (Map.Entry<String, JsonNode> entry : scrubbed.properties()) {
                    out.set(entry.getKey(), entry.getValue());
                }
            }
        }
        if (formId != null) {
            out.put("formId", formId.toString());
        }
        if (formVersionId != null) {
            out.put("formVersionId", formVersionId.toString());
        }
        out.put("sourceEventType", sourceEventType);
        return out;
    }

    private void emitFormLifecycleHop(
            UUID orgId,
            UUID formId,
            UUID formVersionId,
            String stepKey,
            String action,
            String status,
            String normalizedType,
            String actorId,
            String actorType,
            List<String> actorRoles,
            JsonNode beforeJson,
            JsonNode afterJson,
            JsonNode metadataJson,
            OffsetDateTime now) {
        Map<String, Object> extraWhat = new LinkedHashMap<>();
        if (formVersionId != null) {
            extraWhat.put("formVersionId", formVersionId.toString());
        }
        extraWhat.put("sourceEventType", normalizedType);
        if (metadataJson != null && metadataJson.isObject()) {
            for (Map.Entry<String, JsonNode> entry : metadataJson.properties()) {
                if (entry.getKey() != null && !TrackerEventClient.isPiiKey(entry.getKey()) && entry.getValue().isValueNode()) {
                    extraWhat.put(entry.getKey(), entry.getValue().asText());
                }
            }
        }
        ObjectNode payload = trackerEventClient.buildCanonicalPayload(
                actorId,
                actorType,
                actorRoles,
                "REGISTRATION_FORM",
                formId.toString(),
                "Registration form " + stepKey.toLowerCase(Locale.ROOT).replace('_', ' '),
                now,
                extractChangedFields(beforeJson, afterJson),
                beforeJson,
                afterJson,
                normalizedType.toUpperCase(Locale.ROOT).replace('.', '_'),
                null,
                null,
                extraWhat);
        trackerEventClient.emitProcessHop(
                orgId,
                TrackerEventClient.formHopIdempotencyKey(formId, stepKey, UUID.randomUUID().toString()),
                TrackerEventClient.PROCESS_FORM_LIFECYCLE,
                formId.toString(),
                null,
                null,
                stepKey,
                action,
                status,
                actorId,
                null,
                now,
                payload);
    }

    private String mapFormLifecycleStepKey(String normalizedType) {
        return switch (normalizedType) {
            case "form.created" -> "CREATED";
            case "form.draft_saved", "form.basics_updated", "form.version_stamped" -> "DRAFT_SAVED";
            case "form.published" -> "PUBLISHED";
            case "form.archived", "form.closed" -> "ARCHIVED";
            default -> null;
        };
    }

    private String mapLifecycleStepKey(String normalizedType) {
        return switch (normalizedType) {
            case "draft.saved" -> "DRAFT_SAVED";
            case "submission.submitted" -> "SUBMITTED";
            case "registration.edited" -> "EDITED";
            case "registration.swapped" -> "OPTION_SWAPPED";
            case "registration.cancel_confirmed" -> "CANCELLED";
            case "submission.status_changed", "submission.admin_fields_updated" -> "ADMIN_UPDATED";
            default -> null;
        };
    }

    private List<String> extractChangedFields(JsonNode beforeJson, JsonNode afterJson) {
        Set<String> keys = new LinkedHashSet<>();
        if (beforeJson != null && beforeJson.isObject()) {
            beforeJson.propertyNames().stream()
                    .filter(k -> k != null && !TrackerEventClient.isPiiKey(k))
                    .forEach(keys::add);
        }
        if (afterJson != null && afterJson.isObject()) {
            afterJson.propertyNames().stream()
                    .filter(k -> k != null && !TrackerEventClient.isPiiKey(k))
                    .forEach(keys::add);
        }
        return new ArrayList<>(keys);
    }

    private RegistrationForm resolveForm(
            TrackingEventItemRequestDto item,
            Map<UUID, RegistrationForm> byIdCache,
            Map<String, RegistrationForm> bySlugCache) {
        if (item.getFormId() != null) {
            return byIdCache.computeIfAbsent(item.getFormId(), id -> formRepository.findById(id).orElse(null));
        }
        if (item.getFormSlug() != null && !item.getFormSlug().isBlank()) {
            String slug = item.getFormSlug().trim();
            return bySlugCache.computeIfAbsent(slug, s -> formRepository.findBySlug(s).orElse(null));
        }
        return null;
    }

    private RegistrationForm requireFormForOrg(UUID orgId, UUID formId) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }
        return form;
    }

    private void checkRateLimit(String key, int incomingCount) {
        long now = Instant.now().toEpochMilli();
        Deque<Long> bucket = rateLimitBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (bucket) {
            while (!bucket.isEmpty() && now - bucket.peekFirst() > RATE_WINDOW_MS) {
                bucket.pollFirst();
            }
            if (bucket.size() + incomingCount > RATE_LIMIT_EVENTS_PER_MINUTE) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                        "Tracking rate limit exceeded (" + RATE_LIMIT_EVENTS_PER_MINUTE + " events/min)");
            }
            for (int i = 0; i < incomingCount; i++) {
                bucket.addLast(now);
            }
        }
    }

    public boolean isAdmin(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || auth.getAuthorities() == null) {
            return false;
        }
        for (GrantedAuthority authority : auth.getAuthorities()) {
            if (authority.getAuthority() != null
                    && ADMIN_ROLE_NAMES.contains(authority.getAuthority().toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private String resolveActorRole(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            return "ANONYMOUS";
        }
        if (isAdmin(auth)) {
            for (GrantedAuthority authority : auth.getAuthorities()) {
                String name = authority.getAuthority();
                if (name != null && name.toUpperCase(Locale.ROOT).contains("OWNER")) {
                    return "OWNER";
                }
            }
            return "ADMIN";
        }
        return "REGISTRANT";
    }
}
