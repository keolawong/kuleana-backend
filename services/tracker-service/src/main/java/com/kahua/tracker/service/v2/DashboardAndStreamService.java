package com.kahua.tracker.service.v2;

import com.kahua.tracker.dto.v2.ProcessV2Dtos.HourlyMetricPoint;
import com.kahua.tracker.dto.v2.ProcessV2Dtos.MetricsSummaryResponse;
import com.kahua.tracker.util.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Serves pre-aggregated CQRS dashboard KPI metrics and manages live SSE event streams.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DashboardAndStreamService {

    private final JdbcTemplate jdbcTemplate;
    private final CopyOnWriteArrayList<OrgEmitter> emitters = new CopyOnWriteArrayList<>();

    private record OrgEmitter(UUID orgId, SseEmitter emitter) {}

    public MetricsSummaryResponse getMetricsSummary(UUID orgId) {
        long active = 0, blocked = 0, atRisk = 0, failed24h = 0, completed1h = 0;
        OffsetDateTime updatedAt = OffsetDateTime.now();

        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT active_count, blocked_control_count, sla_at_risk_count, failed_24h_count, completed_1h_count, updated_at " +
                            "FROM tracker.dashboard_kpi_snapshot WHERE org_id = ?",
                    orgId
            );
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                active = toLong(r.get("active_count"));
                blocked = toLong(r.get("blocked_control_count"));
                atRisk = toLong(r.get("sla_at_risk_count"));
                failed24h = toLong(r.get("failed_24h_count"));
                completed1h = toLong(r.get("completed_1h_count"));
                if (r.get("updated_at") instanceof OffsetDateTime odt) {
                    updatedAt = odt;
                }
            }
        } catch (Exception e) {
            log.debug("dashboard_kpi_snapshot unavailable, returning zeros: {}", e.getMessage());
        }

        List<HourlyMetricPoint> hourly = List.of();
        try {
            hourly = jdbcTemplate.query(
                    """
                    SELECT bucket_hour, SUM(started_count) AS started, SUM(completed_count) AS completed,
                           SUM(failed_count) AS failed,
                           CASE WHEN SUM(completed_count) > 0
                                THEN SUM(total_duration_ms)::double precision / SUM(completed_count)
                                ELSE 0 END AS avg_ms
                    FROM tracker.dashboard_metrics_hourly
                    WHERE org_id = ? AND bucket_hour >= NOW() - INTERVAL '24 hours'
                    GROUP BY bucket_hour
                    ORDER BY bucket_hour ASC
                    """,
                    (rs, rowNum) -> new HourlyMetricPoint(
                            rs.getObject("bucket_hour", OffsetDateTime.class),
                            rs.getLong("started"),
                            rs.getLong("completed"),
                            rs.getLong("failed"),
                            rs.getDouble("avg_ms")
                    ),
                    orgId
            );
        } catch (Exception e) {
            log.debug("dashboard_metrics_hourly unavailable, returning empty series: {}", e.getMessage());
        }

        return new MetricsSummaryResponse(active, blocked, atRisk, failed24h, completed1h, hourly, updatedAt);
    }

    public void publishStreamEvent(UUID orgId, String eventType, UUID processId, UUID rootProcessId, String status) {
        UUID eventId = UuidV7.generate();
        OffsetDateTime now = OffsetDateTime.now();

        Map<String, Object> payload = Map.of(
                "eventId", eventId.toString(),
                "type", eventType,
                "processId", processId != null ? processId.toString() : "",
                "rootProcessId", rootProcessId != null ? rootProcessId.toString() : "",
                "status", status != null ? status : "",
                "occurredAt", now.toString()
        );

        try {
            jdbcTemplate.update(
                    "INSERT INTO tracker.stream_event (org_id, event_type, process_id, root_process_id, payload_jsonb, created_at) " +
                            "VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?)",
                    orgId, eventType, processId, rootProcessId,
                    com.kahua.tracker.util.CanonicalJson.serialize(payload), now
            );
        } catch (Exception e) {
            log.debug("stream_event insert skipped: {}", e.getMessage());
        }

        for (OrgEmitter oe : emitters) {
            if (!oe.orgId().equals(orgId)) continue;
            try {
                oe.emitter().send(SseEmitter.event()
                        .id(eventId.toString())
                        .name(eventType)
                        .data(payload));
            } catch (IOException ex) {
                emitters.remove(oe);
            }
        }
    }

    public SseEmitter subscribe(UUID orgId, String lastEventId) {
        SseEmitter emitter = new SseEmitter(180_000L);
        OrgEmitter entry = new OrgEmitter(orgId, emitter);
        emitters.add(entry);

        emitter.onCompletion(() -> emitters.remove(entry));
        emitter.onTimeout(() -> {
            emitters.remove(entry);
            emitter.complete();
        });
        emitter.onError(ex -> emitters.remove(entry));

        try {
            emitter.send(SseEmitter.event()
                    .name("OPEN")
                    .data(Map.of(
                            "status", "connected",
                            "orgId", orgId.toString(),
                            "resumeFrom", lastEventId != null ? lastEventId : ""
                    )));
        } catch (IOException e) {
            emitters.remove(entry);
            emitter.completeWithError(e);
        }

        return emitter;
    }

    public void sendHeartbeats() {
        String ts = OffsetDateTime.now().toString();
        for (OrgEmitter oe : emitters) {
            try {
                oe.emitter().send(SseEmitter.event().name("HEARTBEAT").data(Map.of("ts", ts)));
            } catch (IOException ex) {
                emitters.remove(oe);
            }
        }
    }

    private static long toLong(Object val) {
        if (val instanceof Number n) return n.longValue();
        return 0L;
    }
}
