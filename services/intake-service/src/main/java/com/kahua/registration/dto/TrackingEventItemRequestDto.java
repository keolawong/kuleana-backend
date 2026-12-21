package com.kahua.registration.dto;

import com.kahua.registration.entity.TrackingCategory;
import com.kahua.registration.entity.TrackingStatus;
import jakarta.validation.constraints.NotBlank;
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
public class TrackingEventItemRequestDto {
    private UUID formId;
    private String formSlug;
    private UUID formVersionId;
    private UUID submissionId;
    private TrackingCategory category;

    @NotBlank
    private String eventType;

    private String stepId;
    private String entityType;
    private String entityId;
    private Integer durationMs;
    private TrackingStatus status;
    private String errorCode;
    private JsonNode metadata;
    private OffsetDateTime clientTimestampUtc;
}
