package com.kuleanasystems.auth.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.entity.AccessAuditLog;
import com.kuleanasystems.auth.repository.AccessAuditLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Append-only writer/reader for {@code auth.access_audit_log}.
 */
@Service
@RequiredArgsConstructor
public class AuditLogService {

    private final AccessAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public void record(
            UUID actorUserId,
            String actorUsername,
            String action,
            UUID fromOrgId,
            UUID toOrgId,
            String targetType,
            UUID targetId,
            boolean isSuperAdmin,
            String reason,
            Object before,
            Object after,
            HttpServletRequest request
    ) {
        String ipHash = request != null ? sha256OrNull(request.getRemoteAddr()) : null;
        String uaHash = request != null ? sha256OrNull(request.getHeader("User-Agent")) : null;

        AccessAuditLog entry = AccessAuditLog.builder()
                .occurredAt(OffsetDateTime.now())
                .actorUserId(actorUserId)
                .actorUsername(actorUsername != null ? actorUsername : "unknown")
                .action(action)
                .fromOrgId(fromOrgId)
                .toOrgId(toOrgId)
                .targetType(targetType)
                .targetId(targetId)
                .isSuperAdmin(isSuperAdmin)
                .reason(reason)
                .ipHash(ipHash)
                .userAgentHash(uaHash)
                .beforeJson(toJsonOrNull(before))
                .afterJson(toJsonOrNull(after))
                .build();

        auditLogRepository.save(entry);
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.AuditLogResponse> findByOrg(UUID orgId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 500);
        return auditLogRepository.findByToOrgIdOrFromOrgIdOrderByOccurredAtDesc(
                        orgId, orgId, PageRequest.of(0, safeLimit))
                .stream()
                .map(AuditLogService::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.AuditLogResponse> findAll(int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 500);
        return auditLogRepository.findAllByOrderByOccurredAtDesc(PageRequest.of(0, safeLimit))
                .stream()
                .map(AuditLogService::toResponse)
                .toList();
    }

    private String toJsonOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{\"error\":\"serialization_failed\"}";
        }
    }

    private static String sha256OrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            return null;
        }
    }

    private static AccessDtos.AuditLogResponse toResponse(AccessAuditLog e) {
        return new AccessDtos.AuditLogResponse(
                e.getId(),
                e.getOccurredAt(),
                e.getActorUserId(),
                e.getActorUsername(),
                e.getAction(),
                e.getFromOrgId(),
                e.getToOrgId(),
                e.getTargetType(),
                e.getTargetId(),
                Boolean.TRUE.equals(e.getIsSuperAdmin()),
                e.getReason(),
                e.getBeforeJson(),
                e.getAfterJson()
        );
    }
}
