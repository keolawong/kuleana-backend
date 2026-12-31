package com.kuleanasystems.auth.tracker;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-blocking internal HTTP client for publishing process hops and audit-only
 * events to {@code tracker-service}.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Targets {@code POST /api/internal/ingest/events} and {@code POST /api/internal/ingest/audit}.</li>
 *   <li>Sends {@code X-Internal-Service-Key} and {@code X-Org-Id} headers.</li>
 *   <li>Dispatches asynchronously on daemon worker threads so auth transactions never block.</li>
 *   <li>Never throws or rolls back the calling auth transaction if Tracker is disabled or unreachable.</li>
 * </ul>
 */
@Slf4j
@Component
public class TrackerEventClient {

    public static final String INTERNAL_KEY_HEADER = "X-Internal-Service-Key";
    public static final String ORG_ID_HEADER = "X-Org-Id";
    public static final String EVENTS_PATH = "/api/internal/ingest/events";
    public static final String AUDIT_PATH = "/api/internal/ingest/audit";

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private final RestClient restClient;
    private final String internalServiceKey;
    private final boolean enabled;
    private final Executor executor;

    @Autowired
    public TrackerEventClient(
            @Value("${tracker.base-url:http://tracker-service:8082}") String baseUrl,
            @Value("${security.internal.service-key:}") String internalServiceKey,
            @Value("${tracker.enabled:true}") boolean enabled,
            @Value("${tracker.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${tracker.read-timeout-ms:3000}") int readTimeoutMs
    ) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(Math.max(100, connectTimeoutMs)));
        requestFactory.setReadTimeout(Duration.ofMillis(Math.max(100, readTimeoutMs)));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl != null ? baseUrl.trim() : "")
                .requestFactory(requestFactory)
                .build();
        this.internalServiceKey = internalServiceKey != null ? internalServiceKey : "";
        this.enabled = enabled && baseUrl != null && !baseUrl.isBlank();
        this.executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable, "auth-tracker-emitter-" + THREAD_COUNTER.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Package-private constructor for deterministic unit testing.
     */
    TrackerEventClient(RestClient restClient, String internalServiceKey, boolean enabled, Executor executor) {
        this.restClient = restClient;
        this.internalServiceKey = internalServiceKey != null ? internalServiceKey : "";
        this.enabled = enabled;
        this.executor = executor != null ? executor : Runnable::run;
    }

    public boolean emitProcessHop(UUID orgId, TrackerEventDtos.ProcessHopEvent event) {
        return dispatch(EVENTS_PATH, orgId, event,
                event != null ? event.processDefCode() + ":" + event.stepKey() : "null",
                event != null ? event.idempotencyKey() : "null");
    }

    public boolean emitAuditEvent(UUID orgId, TrackerEventDtos.AuditOnlyEvent event) {
        return dispatch(AUDIT_PATH, orgId, event,
                event != null ? "AUDIT:" + event.action() : "null",
                event != null ? event.idempotencyKey() : "null");
    }

    private boolean dispatch(String path, UUID orgId, Object body, String label, String idempotencyKey) {
        if (!enabled) {
            log.debug("Tracker emitter disabled; skipping {} ({})", label, idempotencyKey);
            return false;
        }
        if (body == null) {
            return false;
        }
        try {
            executor.execute(() -> postSafely(path, orgId, body, label, idempotencyKey));
            return true;
        } catch (Exception ex) {
            log.warn("Non-blocking tracker dispatch rejected for {} (orgId={}, key={}): {}",
                    label, orgId, idempotencyKey, ex.getMessage());
            return false;
        }
    }

    private void postSafely(String path, UUID orgId, Object body, String label, String idempotencyKey) {
        try {
            RestClient.RequestBodySpec req = restClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON);
            if (!internalServiceKey.isBlank()) {
                req = req.header(INTERNAL_KEY_HEADER, internalServiceKey);
            }
            if (orgId != null) {
                req = req.header(ORG_ID_HEADER, orgId.toString());
            }
            req.body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Non-blocking tracker emit failed for {} (orgId={}, key={}): {}",
                    label, orgId, idempotencyKey, ex.getMessage());
        }
    }
}
