package com.kahua.assets.tracker;

import com.kahua.assets.tracker.TrackerEventDtos.AuditIngestRequest;
import com.kahua.assets.tracker.TrackerEventDtos.BulkIngestRequest;
import com.kahua.assets.tracker.TrackerEventDtos.IngestEventItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-blocking HTTP emitter for tracker-service internal ingest endpoints.
 * Guarantees that primary assets-service transactions never fail or roll back
 * when tracker-service is unreachable or returns an error.
 */
@Component
public class TrackerEventClient {

    public static final int MAX_BULK_BATCH_SIZE = 500;
    public static final String HEADER_INTERNAL_SERVICE_KEY = "X-Internal-Service-Key";
    public static final String HEADER_ORG_ID = "X-Org-Id";

    private static final Logger log = LoggerFactory.getLogger(TrackerEventClient.class);

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "pwd", "secret", "clientsecret", "client_secret",
            "token", "accesstoken", "access_token", "refreshtoken", "refresh_token",
            "apikey", "api_key", "authorization", "cookie", "setcookie", "set_cookie",
            "ssn", "socialsecurity", "social_security", "taxid", "tax_id",
            "email", "emailaddress", "email_address",
            "phone", "phonenumber", "phone_number", "mobile",
            "creditcard", "credit_card", "cardnumber", "card_number", "cvv", "cvc",
            "bankaccount", "bank_account", "routingnumber", "routing_number",
            "dob", "dateofbirth", "date_of_birth", "address",
            "firstname", "first_name", "lastname", "last_name",
            "fullname", "full_name", "name", "captainname", "captain_name",
            "guardian", "minor", "signature", "esign",
            "emergencycontact", "emergency_contact", "notes"
    );

    private final RestClient restClient;
    private final String internalServiceKey;
    private final boolean enabled;
    private final ExecutorService executor;

    @Autowired
    public TrackerEventClient(
            @Value("${kahua.tracker.base-url:http://tracker-service:8082}") String baseUrl,
            @Value("${kahua.tracker.ingest-enabled:${TRACKER_INGEST_ENABLED:true}}") boolean enabled,
            @Value("${security.internal.service-key:${INTERNAL_SERVICE_KEY:${INTERNAL_TASK_API_KEY:}}}") String internalServiceKey,
            @Value("${kahua.tracker.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${kahua.tracker.read-timeout-ms:5000}") int readTimeoutMs
    ) {
        this(buildRestClient(baseUrl, connectTimeoutMs, readTimeoutMs), enabled, internalServiceKey, defaultExecutor());
    }

    TrackerEventClient(RestClient restClient, boolean enabled, String internalServiceKey, ExecutorService executor) {
        this.restClient = restClient;
        this.enabled = enabled;
        this.internalServiceKey = internalServiceKey != null ? internalServiceKey : "";
        this.executor = executor;
    }

    private static RestClient buildRestClient(String baseUrl, int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder()
                .baseUrl(normalizeServiceBaseUrl(baseUrl))
                .requestFactory(requestFactory)
                .build();
    }

    private static ExecutorService defaultExecutor() {
        AtomicInteger counter = new AtomicInteger(1);
        return Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "assets-tracker-emitter-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    static String normalizeServiceBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "http://tracker-service:8082";
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith("/api")) {
            trimmed = trimmed.substring(0, trimmed.length() - 4);
        }
        return trimmed;
    }

    public void emitEvent(UUID orgId, IngestEventItem item) {
        if (!enabled || item == null) {
            return;
        }
        IngestEventItem scrubbed = scrubItem(item);
        submit(() -> sendEventSync(orgId, scrubbed));
    }

    public void emitBulkEvents(UUID orgId, List<IngestEventItem> items) {
        if (!enabled || items == null || items.isEmpty()) {
            return;
        }
        List<IngestEventItem> scrubbed = items.stream()
                .filter(java.util.Objects::nonNull)
                .map(TrackerEventClient::scrubItem)
                .toList();
        if (scrubbed.isEmpty()) {
            return;
        }
        submit(() -> sendBulkEventsSync(orgId, scrubbed));
    }

    public void emitAudit(UUID orgId, AuditIngestRequest request) {
        if (!enabled || request == null) {
            return;
        }
        AuditIngestRequest scrubbed = scrubAudit(request);
        submit(() -> sendAuditSync(orgId, scrubbed));
    }

    void sendEventSync(UUID orgId, IngestEventItem item) {
        try {
            var spec = restClient.post()
                    .uri("/api/internal/ingest/events")
                    .contentType(MediaType.APPLICATION_JSON);
            if (!internalServiceKey.isBlank()) {
                spec = spec.header(HEADER_INTERNAL_SERVICE_KEY, internalServiceKey);
            }
            if (orgId != null) {
                spec = spec.header(HEADER_ORG_ID, orgId.toString());
            }
            spec.body(item).retrieve().toBodilessEntity();
        } catch (Exception e) {
            log.warn("Non-blocking tracker event emit failed [key={}, process={}, step={}]: {}",
                    item.idempotencyKey(), item.processDefCode(), item.stepKey(), e.getMessage());
        }
    }

    void sendBulkEventsSync(UUID orgId, List<IngestEventItem> items) {
        for (int start = 0; start < items.size(); start += MAX_BULK_BATCH_SIZE) {
            int end = Math.min(start + MAX_BULK_BATCH_SIZE, items.size());
            List<IngestEventItem> chunk = items.subList(start, end);
            try {
                var spec = restClient.post()
                        .uri("/api/internal/ingest/events/bulk")
                        .contentType(MediaType.APPLICATION_JSON);
                if (!internalServiceKey.isBlank()) {
                    spec = spec.header(HEADER_INTERNAL_SERVICE_KEY, internalServiceKey);
                }
                if (orgId != null) {
                    spec = spec.header(HEADER_ORG_ID, orgId.toString());
                }
                spec.body(new BulkIngestRequest(chunk)).retrieve().toBodilessEntity();
            } catch (Exception e) {
                log.warn("Non-blocking tracker bulk emit failed [chunk={}..{}, size={}]: {}",
                        start, end, chunk.size(), e.getMessage());
            }
        }
    }

    void sendAuditSync(UUID orgId, AuditIngestRequest request) {
        try {
            var spec = restClient.post()
                    .uri("/api/internal/ingest/audit")
                    .contentType(MediaType.APPLICATION_JSON);
            if (!internalServiceKey.isBlank()) {
                spec = spec.header(HEADER_INTERNAL_SERVICE_KEY, internalServiceKey);
            }
            if (orgId != null) {
                spec = spec.header(HEADER_ORG_ID, orgId.toString());
            }
            spec.body(request).retrieve().toBodilessEntity();
        } catch (Exception e) {
            log.warn("Non-blocking tracker audit emit failed [key={}, action={}, entityType={}]: {}",
                    request.idempotencyKey(), request.action(), request.entityType(), e.getMessage());
        }
    }

    private void submit(Runnable task) {
        try {
            executor.execute(task);
        } catch (Exception e) {
            log.warn("Unable to schedule async tracker emit: {}", e.getMessage());
        }
    }

    static IngestEventItem scrubItem(IngestEventItem item) {
        return new IngestEventItem(
                item.idempotencyKey(),
                item.processDefCode(),
                item.externalId(),
                item.parentProcessId(),
                item.parentHopId(),
                item.stepKey(),
                item.action(),
                item.status(),
                item.ownerId(),
                item.handoffTo(),
                item.occurredAt(),
                scrubMap(item.payload()),
                item.parentProcessDefCode(),
                item.parentExternalId()
        );
    }

    static AuditIngestRequest scrubAudit(AuditIngestRequest req) {
        return new AuditIngestRequest(
                req.idempotencyKey(),
                req.action(),
                req.entityType(),
                req.entityId(),
                req.actorId(),
                req.actorType(),
                req.actorRoles(),
                req.processId(),
                req.rootProcessId(),
                req.parentProcessId(),
                req.hopId(),
                req.correlationId(),
                req.requestId(),
                req.reasonCode(),
                req.controlId(),
                req.outcome(),
                scrubMap(req.before()),
                scrubMap(req.after())
        );
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> scrubMap(Map<String, Object> input) {
        if (input == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String key = entry.getKey();
            if (isSensitiveKey(key)) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> map) {
                result.put(key, scrubMap((Map<String, Object>) map));
            } else if (value instanceof List<?> list) {
                List<Object> cleaned = new ArrayList<>(list.size());
                for (Object elem : list) {
                    if (elem instanceof Map<?, ?> elemMap) {
                        cleaned.add(scrubMap((Map<String, Object>) elemMap));
                    } else {
                        cleaned.add(elem);
                    }
                }
                result.put(key, cleaned);
            } else {
                result.put(key, value);
            }
        }
        return result;
    }

    static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEYS.contains(lower)) {
            return true;
        }
        return lower.contains("password")
                || lower.contains("secret")
                || lower.contains("token")
                || lower.contains("apikey")
                || lower.contains("email")
                || lower.contains("phone")
                || lower.contains("firstname")
                || lower.contains("lastname")
                || lower.contains("fullname");
    }
}
