package com.kahua.registration.controller;

import com.kahua.registration.dto.*;
import com.kahua.registration.entity.TrackingCategory;
import com.kahua.registration.entity.TrackingSource;
import com.kahua.registration.service.IntakeTrackingService;
import com.kahua.registration.security.IntakeTenantUtil;
import com.kuleanasystems.security.annotation.AuthenticatedEndpoint;
import com.kuleanasystems.security.annotation.PublicEndpoint;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/registration")
@RequiredArgsConstructor
public class TrackingController {

    private final IntakeTrackingService trackingService;
    private final ObjectMapper objectMapper;

    @PostMapping(
            value = "/tracking/events",
            consumes = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_PLAIN_VALUE}
    )
    @PublicEndpoint
    public ResponseEntity<TrackingEventBatchResponseDto> ingestEvents(
            @RequestBody String rawBody,
            Authentication auth,
            HttpServletRequest servletRequest) {
        TrackingEventBatchRequestDto request;
        try {
            request = objectMapper.readValue(rawBody, TrackingEventBatchRequestDto.class);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid tracking event batch payload");
        }
        String clientIp = resolveClientIp(servletRequest);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(trackingService.ingestClientBatch(request, auth, clientIp));
    }

    @GetMapping("/admin/forms/{formId}/activity")
    @RequiresAccess(app = SubApp.INTAKE, minTier = AccessTier.MANAGER)
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER') or hasAnyAuthority('APP_INTAKE_ORG_ADMIN', 'APP_INTAKE_MANAGER', 'APP_INTAKE_APPROVER')")
    public ResponseEntity<TrackingActivityPageDto> getFormActivity(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) TrackingCategory category,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String actorUserId,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) TrackingSource source,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(trackingService.getFormActivity(
                orgId, formId, category, eventType, actorUserId, entityType, source, from, to, page, size));
    }

    @GetMapping("/admin/forms/{formId}/activity/funnel")
    @RequiresAccess(app = SubApp.INTAKE, minTier = AccessTier.MANAGER)
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER') or hasAnyAuthority('APP_INTAKE_ORG_ADMIN', 'APP_INTAKE_MANAGER', 'APP_INTAKE_APPROVER')")
    public ResponseEntity<TrackingFunnelSummaryDto> getFormFunnel(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(trackingService.getFormFunnelSummary(orgId, formId, from, to));
    }

    @GetMapping("/admin/submissions/{id}/activity")
    @RequiresAccess(app = SubApp.INTAKE, minTier = AccessTier.MANAGER)
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER') or hasAnyAuthority('APP_INTAKE_ORG_ADMIN', 'APP_INTAKE_MANAGER', 'APP_INTAKE_APPROVER')")
    public ResponseEntity<List<TrackingEventDto>> getAdminSubmissionActivity(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(trackingService.getAdminSubmissionActivity(orgId, id));
    }

    @GetMapping("/my-submissions/{id}/activity")
    @AuthenticatedEndpoint
    public ResponseEntity<List<TrackingEventDto>> getMySubmissionActivity(
            @PathVariable UUID id,
            Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return ResponseEntity.ok(trackingService.getMySubmissionActivity(id, auth.getName()));
    }

    private UUID resolveRequiredOrgId(String orgIdHeader, Authentication auth) {
        UUID orgId = IntakeTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        if (orgId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "X-Org-Id header is required");
        }
        return orgId;
    }

    private String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
