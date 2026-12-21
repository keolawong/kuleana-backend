package com.kahua.registration.dto;

import com.kahua.registration.entity.TrackingCategory;
import com.kahua.registration.entity.TrackingSource;
import com.kahua.registration.entity.TrackingStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TrackingEventDto {
    private UUID id;
    private UUID formId;
    private UUID formVersionId;
    private UUID submissionId;
    private String sessionId;
    private TrackingCategory category;
    private TrackingSource source;
    private String eventType;
    private String stepId;
    private String entityType;
    private String entityId;
    private String actorUserId;
    private String actorRole;
    private Integer durationMs;
    private TrackingStatus status;
    private String errorCode;
    private JsonNode beforeJson;
    private JsonNode afterJson;
    private JsonNode metadata;
    private OffsetDateTime occurredAtUtc;
}
