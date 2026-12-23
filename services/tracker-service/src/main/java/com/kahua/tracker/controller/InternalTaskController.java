package com.kahua.tracker.controller;

import com.kahua.tracker.service.v2.BatchIngestService;
import com.kuleanasystems.security.InternalApiKeyValidator;
import com.kuleanasystems.security.InternalServiceAuthFilter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * Internal service-to-service webhook endpoints protected by {@link InternalServiceAuthFilter}
 * ({@code ROLE_SERVICE} via {@code X-Internal-Service-Key}).
 */
@RestController
@RequestMapping("/api/internal/tasks")
@RequiredArgsConstructor
@Slf4j
public class InternalTaskController {

    private final BatchIngestService batchIngestService;

    @Value("${security.internal.service-key:}")
    private String internalServiceKey;

    @PostConstruct
    void validateConfig() {
        InternalApiKeyValidator.requireConfigured(internalServiceKey, "security.internal.service-key");
    }

    @PostMapping("/process-batch/{batchId}")
    @PreAuthorize("hasRole('SERVICE')")
    public ResponseEntity<Map<String, Object>> processBatch(
            @PathVariable("batchId") UUID batchId,
            @RequestHeader(value = InternalServiceAuthFilter.HEADER_INTERNAL_KEY, required = false) String serviceKey
    ) {
        if (!InternalApiKeyValidator.isValid(internalServiceKey, serviceKey)) {
            log.warn("Unauthorized attempt to access process-batch webhook for batch: {}", batchId);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        int processed = batchIngestService.processBatch(batchId, "cloud-task-worker");
        return ResponseEntity.ok(Map.of("batchId", batchId.toString(), "processed", processed));
    }
}
