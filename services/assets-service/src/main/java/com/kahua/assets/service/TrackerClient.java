package com.kahua.assets.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Query client for tracker-service v2 process timeline APIs:
 * {@code GET /api/v2/processes?q={externalId}&limit=10} and
 * {@code GET /api/v2/processes/{id}/steps}.
 */
@Component
public class TrackerClient {

    private final RestClient restClient;

    public TrackerClient(@Value("${kahua.tracker.base-url:http://tracker-service:8082}") String baseUrl) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        this.restClient = RestClient.builder()
                .baseUrl(normalizeBaseUrl(baseUrl))
                .requestFactory(requestFactory)
                .build();
    }

    static String normalizeBaseUrl(String baseUrl) {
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

    public List<Object> getTimeline(String externalId, String token) {
        return getTimeline(externalId, token, null);
    }

    @SuppressWarnings("unchecked")
    public List<Object> getTimeline(String externalId, String token, String orgId) {
        var pageSpec = restClient.get()
                .uri("/api/v2/processes?q={id}&limit=10", externalId);
        if (token != null && !token.isBlank()) {
            pageSpec = pageSpec.header("Authorization", "Bearer " + token);
        }
        if (orgId != null && !orgId.isBlank()) {
            pageSpec = pageSpec.header("X-Org-Id", orgId);
        }

        Map<String, Object> page = pageSpec.retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (page == null) {
            return List.of();
        }

        Object itemsObj = page.get("items");
        if (!(itemsObj instanceof List<?> items) || items.isEmpty()) {
            return List.of();
        }

        List<Object> timeline = new ArrayList<>();
        for (Object itemObj : items) {
            if (!(itemObj instanceof Map<?, ?> rawItem)) {
                continue;
            }
            Map<String, Object> processMap = new LinkedHashMap<>((Map<String, Object>) rawItem);
            Object idObj = processMap.get("id");
            if (idObj != null) {
                List<Map<String, Object>> steps = getSteps(idObj.toString(), token, orgId);
                processMap.put("steps", steps);
                processMap.put("actions", steps);
            }
            timeline.add(processMap);
        }
        return timeline;
    }

    public List<Map<String, Object>> getSteps(String processId, String token, String orgId) {
        var spec = restClient.get()
                .uri("/api/v2/processes/{id}/steps", processId);
        if (token != null && !token.isBlank()) {
            spec = spec.header("Authorization", "Bearer " + token);
        }
        if (orgId != null && !orgId.isBlank()) {
            spec = spec.header("X-Org-Id", orgId);
        }
        List<Map<String, Object>> steps = spec.retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return steps != null ? steps : List.of();
    }
}
