package com.kahua.registration.service;

import com.kahua.registration.dto.*;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.RegistrationFormRepository;
import com.kahua.registration.repository.RegistrationSubmissionRepository;
import com.kahua.registration.repository.RegistrationTrackingEventRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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

    private static final Set<String> FUNNEL_EVENT_TYPES = Set.of(
            "form.viewed",
            "submission.submitted",
            "wizard.step_entered",
            "wizard.step_completed",
            "wizard.step_abandoned",
            "validation.error"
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

    private final RegistrationTrackingEventRepository trackingRepository;
    private final RegistrationFormRepository formRepository;
    private final RegistrationSubmissionRepository submissionRepository;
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
            RegistrationTrackingEvent event = RegistrationTrackingEvent.builder()
                    .orgId(orgId)
                    .formId(formId)
                    .formVersionId(formVersionId)
                    .submissionId(submissionId)
                    .category(category != null ? category : TrackingCategory.ADMIN_BUILDER)
                    .source(TrackingSource.SERVER)
                    .eventType(truncate(eventType.trim(), 100))
                    .entityType(truncate(entityType, 64))
                    .entityId(truncate(entityId, 128))
                    .actorUserId(truncate(resolvedActorUserId, 255))
                    .actorRole(truncate(resolvedActorRole != null ? resolvedActorRole : "SYSTEM", 64))
                    .status(TrackingStatus.SUCCESS)
                    .beforeJson(beforeJson)
                    .afterJson(afterJson)
                    .metadataJson(metadataJson != null ? metadataJson : objectMapper.createObjectNode())
                    .occurredAtUtc(OffsetDateTime.now())
                    .build();
            trackingRepository.save(event);
        } catch (Exception ex) {
            log.warn("Failed to record server tracking event '{}' for org {}: {}", eventType, orgId, ex.getMessage());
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

    @Transactional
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
        String actorUserId = (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal()))
                ? auth.getName()
                : null;
        String actorRole = resolveActorRole(auth);

        Map<UUID, RegistrationForm> formByIdCache = new HashMap<>();
        Map<String, RegistrationForm> formBySlugCache = new HashMap<>();
        List<RegistrationTrackingEvent> toPersist = new ArrayList<>();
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
            UUID formId = resolvedForm != null ? resolvedForm.getId() : null;

            if (orgId == null && item.getSubmissionId() != null) {
                Optional<RegistrationSubmission> subOpt = submissionRepository.findById(item.getSubmissionId());
                if (subOpt.isPresent()) {
                    orgId = subOpt.get().getOrgId();
                    if (formId == null && subOpt.get().getForm() != null) {
                        formId = subOpt.get().getForm().getId();
                    }
                }
            }

            if (orgId == null) {
                // Server must always resolve orgId from authoritative entities; reject unresolvable events
                rejected++;
                continue;
            }

            JsonNode scrubbedMetadata = scrubPii(item.getMetadata());

            toPersist.add(RegistrationTrackingEvent.builder()
                    .orgId(orgId)
                    .formId(formId)
                    .formVersionId(item.getFormVersionId())
                    .submissionId(item.getSubmissionId())
                    .sessionId(truncate(request.getSessionId(), 128))
                    .category(resolvedCategory)
                    .source(TrackingSource.CLIENT)
                    .eventType(truncate(eventType, 100))
                    .stepId(truncate(item.getStepId(), 64))
                    .entityType(truncate(item.getEntityType(), 64))
                    .entityId(truncate(item.getEntityId(), 128))
                    .actorUserId(truncate(actorUserId, 255))
                    .actorRole(truncate(actorRole, 64))
                    .durationMs(item.getDurationMs())
                    .status(item.getStatus() != null ? item.getStatus() : TrackingStatus.SUCCESS)
                    .errorCode(truncate(item.getErrorCode(), 64))
                    .metadataJson(scrubbedMetadata)
                    .clientTimestampUtc(item.getClientTimestampUtc())
                    .occurredAtUtc(OffsetDateTime.now())
                    .build());
        }

        if (!toPersist.isEmpty()) {
            trackingRepository.saveAll(toPersist);
        }

        return TrackingEventBatchResponseDto.builder()
                .accepted(toPersist.size())
                .rejected(rejected)
                .build();
    }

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

        Page<RegistrationTrackingEvent> result = trackingRepository.findFormActivity(
                orgId,
                formId,
                category,
                normalizeOptionalFilter(eventType),
                normalizeOptionalFilter(actorUserId),
                normalizeOptionalFilter(entityType),
                source,
                from,
                to,
                PageRequest.of(safePage, safeSize)
        );

        return TrackingActivityPageDto.builder()
                .items(result.getContent().stream().map(e -> toDto(e, false)).toList())
                .page(safePage)
                .size(safeSize)
                .totalElements(result.getTotalElements())
                .hasMore(result.hasNext())
                .build();
    }

    @Transactional(readOnly = true)
    public TrackingFunnelSummaryDto getFormFunnelSummary(
            UUID orgId,
            UUID formId,
            OffsetDateTime from,
            OffsetDateTime to) {
        requireFormForOrg(orgId, formId);
        List<RegistrationTrackingEvent> events = trackingRepository.findFunnelEvents(
                orgId, formId, FUNNEL_EVENT_TYPES, from, to);

        long totalViews = 0;
        long totalSubmissions = 0;
        Map<String, StepAggregator> stepMap = new LinkedHashMap<>();
        Map<String, Long> validationErrorCounts = new HashMap<>();

        for (RegistrationTrackingEvent e : events) {
            String type = e.getEventType();
            if ("form.viewed".equals(type)) {
                totalViews++;
            } else if ("submission.submitted".equals(type)) {
                totalSubmissions++;
            } else if ("wizard.step_entered".equals(type)
                    || "wizard.step_completed".equals(type)
                    || "wizard.step_abandoned".equals(type)) {
                String stepId = e.getStepId() != null && !e.getStepId().isBlank() ? e.getStepId() : "unknown";
                StepAggregator agg = stepMap.computeIfAbsent(stepId, k -> new StepAggregator());
                if ("wizard.step_entered".equals(type)) {
                    agg.entered++;
                } else if ("wizard.step_completed".equals(type)) {
                    agg.completed++;
                    if (e.getDurationMs() != null && e.getDurationMs() >= 0) {
                        agg.durationSum += e.getDurationMs();
                        agg.durationCount++;
                    }
                } else {
                    agg.abandoned++;
                    if (e.getDurationMs() != null && e.getDurationMs() >= 0) {
                        agg.durationSum += e.getDurationMs();
                        agg.durationCount++;
                    }
                }
            } else if ("validation.error".equals(type)) {
                JsonNode meta = e.getMetadataJson();
                String fieldKey = meta != null && meta.hasNonNull("fieldKey")
                        ? meta.get("fieldKey").asText("unknown")
                        : "unknown";
                String rule = meta != null && meta.hasNonNull("rule")
                        ? meta.get("rule").asText(e.getErrorCode() != null ? e.getErrorCode() : "invalid")
                        : (e.getErrorCode() != null ? e.getErrorCode() : "invalid");
                String key = fieldKey + "\u0000" + rule;
                validationErrorCounts.merge(key, 1L, Long::sum);
            }
        }

        double conversionRate = totalViews > 0
                ? Math.round(((double) totalSubmissions / totalViews) * 10000.0) / 10000.0
                : 0.0;

        List<TrackingFunnelStepDto> steps = stepMap.entrySet().stream()
                .map(entry -> {
                    StepAggregator agg = entry.getValue();
                    Long avgDuration = agg.durationCount > 0 ? agg.durationSum / agg.durationCount : null;
                    return TrackingFunnelStepDto.builder()
                            .stepId(entry.getKey())
                            .enteredCount(agg.entered)
                            .completedCount(agg.completed)
                            .abandonedCount(agg.abandoned)
                            .avgDurationMs(avgDuration)
                            .build();
                })
                .toList();

        List<TrackingValidationErrorCountDto> topErrors = validationErrorCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5)
                .map(entry -> {
                    String[] parts = entry.getKey().split("\u0000", 2);
                    return TrackingValidationErrorCountDto.builder()
                            .fieldKey(parts[0])
                            .rule(parts.length > 1 ? parts[1] : "invalid")
                            .count(entry.getValue())
                            .build();
                })
                .toList();

        return TrackingFunnelSummaryDto.builder()
                .formId(formId)
                .totalViews(totalViews)
                .totalSubmissions(totalSubmissions)
                .conversionRate(conversionRate)
                .steps(steps)
                .topValidationErrors(topErrors)
                .build();
    }

    @Transactional(readOnly = true)
    public List<TrackingEventDto> getAdminSubmissionActivity(UUID orgId, UUID submissionId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        if (!submission.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Submission belongs to another organization");
        }
        return trackingRepository.findByOrgIdAndSubmissionIdOrderByOccurredAtUtcDesc(orgId, submissionId)
                .stream()
                .map(e -> toDto(e, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<TrackingEventDto> getMySubmissionActivity(UUID submissionId, String currentUserId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        if (currentUserId == null || !submission.getAccountUserId().equals(currentUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to access this submission");
        }
        return trackingRepository.findBySubmissionIdAndCategoryNotInOrderByOccurredAtUtcDesc(
                        submissionId,
                        List.of(TrackingCategory.ADMIN_BUILDER, TrackingCategory.STAFF_REVIEW))
                .stream()
                .map(e -> toDto(e, true))
                .toList();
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

    private JsonNode stripAdminFieldsForRegistrant(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return null;
        }
        ObjectNode out = objectMapper.createObjectNode();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String key = entry.getKey();
            if (key == null) continue;
            String lower = key.toLowerCase(Locale.ROOT);
            if (lower.equals("adminfieldsjson") || lower.equals("adminfields") || lower.equals("admin_fields_json")) {
                continue;
            }
            out.set(key, entry.getValue());
        }
        return out.isEmpty() ? null : out;
    }

    private TrackingEventDto toDto(RegistrationTrackingEvent e, boolean registrantSafe) {
        return TrackingEventDto.builder()
                .id(e.getId())
                .formId(e.getFormId())
                .formVersionId(e.getFormVersionId())
                .submissionId(e.getSubmissionId())
                .sessionId(registrantSafe ? null : e.getSessionId())
                .category(e.getCategory())
                .source(e.getSource())
                .eventType(e.getEventType())
                .stepId(e.getStepId())
                .entityType(e.getEntityType())
                .entityId(e.getEntityId())
                .actorUserId(registrantSafe ? null : e.getActorUserId())
                .actorRole(e.getActorRole())
                .durationMs(e.getDurationMs())
                .status(e.getStatus())
                .errorCode(e.getErrorCode())
                .beforeJson(registrantSafe ? stripAdminFieldsForRegistrant(e.getBeforeJson()) : e.getBeforeJson())
                .afterJson(registrantSafe ? stripAdminFieldsForRegistrant(e.getAfterJson()) : e.getAfterJson())
                .metadata(e.getMetadataJson())
                .occurredAtUtc(e.getOccurredAtUtc())
                .build();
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

    private String normalizeOptionalFilter(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private String truncate(String value, int maxLen) {
        if (value == null) return null;
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static class StepAggregator {
        long entered = 0;
        long completed = 0;
        long abandoned = 0;
        long durationSum = 0;
        long durationCount = 0;
    }
}
