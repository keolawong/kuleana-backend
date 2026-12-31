package com.kahua.tracker.controller;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.BulkIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.service.v2.BatchIngestService;
import com.kuleanasystems.security.InternalApiKeyValidator;
import com.kuleanasystems.security.InternalServiceAuthFilter;
import jakarta.annotation.PostConstruct;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * Internal service-to-service ingestion endpoints protected by {@link InternalServiceAuthFilter}
 * ({@code ROLE_SERVICE} via {@code X-Internal-Service-Key}) and explicit {@code X-Org-Id} header.
 */
@RestController
@RequestMapping("/api/internal/ingest")
@RequiredArgsConstructor
@Slf4j
public class InternalIngestController {

    private static final String HEADER_ORG_ID = "X-Org-Id";
    private static final String DEFAULT_SERVICE_ACTOR = "internal-service";

    private final BatchIngestService batchIngestService;

    @Value("${security.internal.service-key:}")
    private String internalServiceKey;

    @PostConstruct
    void validateConfig() {
        InternalApiKeyValidator.requireConfigured(internalServiceKey, "security.internal.service-key");
    }

    @PostMapping("/events")
    @PreAuthorize("hasRole('SERVICE')")
    public ResponseEntity<IngestAcceptedResponse> ingestSingle(
            @Valid @RequestBody IngestEventItem event,
            @RequestHeader(value = InternalServiceAuthFilter.HEADER_INTERNAL_KEY, required = false) String serviceKey,
            @RequestHeader(value = HEADER_ORG_ID, required = false) String orgIdHeader
    ) {
        if (!InternalApiKeyValidator.isValid(internalServiceKey, serviceKey)) {
            log.warn("Unauthorized attempt to access internal ingest event endpoint");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UUID orgId = requireOrgId(orgIdHeader);
        return ResponseEntity.accepted().body(
                batchIngestService.ingestBatch(orgId, DEFAULT_SERVICE_ACTOR, List.of(event)));
    }

    @PostMapping("/events/bulk")
    @PreAuthorize("hasRole('SERVICE')")
    public ResponseEntity<IngestAcceptedResponse> ingestBulk(
            @Valid @RequestBody BulkIngestRequest request,
            @RequestHeader(value = InternalServiceAuthFilter.HEADER_INTERNAL_KEY, required = false) String serviceKey,
            @RequestHeader(value = HEADER_ORG_ID, required = false) String orgIdHeader
    ) {
        if (!InternalApiKeyValidator.isValid(internalServiceKey, serviceKey)) {
            log.warn("Unauthorized attempt to access internal ingest bulk endpoint");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UUID orgId = requireOrgId(orgIdHeader);
        return ResponseEntity.accepted().body(
                batchIngestService.ingestBatch(orgId, DEFAULT_SERVICE_ACTOR, request.events()));
    }

    @PostMapping("/audit")
    @PreAuthorize("hasRole('SERVICE')")
    public ResponseEntity<AuditIngestResponse> ingestAudit(
            @Valid @RequestBody AuditIngestRequest request,
            @RequestHeader(value = InternalServiceAuthFilter.HEADER_INTERNAL_KEY, required = false) String serviceKey,
            @RequestHeader(value = HEADER_ORG_ID, required = false) String orgIdHeader
    ) {
        if (!InternalApiKeyValidator.isValid(internalServiceKey, serviceKey)) {
            log.warn("Unauthorized attempt to access internal ingest audit endpoint");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UUID orgId = requireOrgId(orgIdHeader);
        return ResponseEntity.accepted().body(
                batchIngestService.ingestAudit(orgId, DEFAULT_SERVICE_ACTOR, "SERVICE", List.of("SERVICE"), request));
    }

    private UUID requireOrgId(String orgIdHeader) {
        if (orgIdHeader == null || orgIdHeader.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing required header: " + HEADER_ORG_ID);
        }
        try {
            return UUID.fromString(orgIdHeader.trim());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid UUID in header " + HEADER_ORG_ID);
        }
    }
}
