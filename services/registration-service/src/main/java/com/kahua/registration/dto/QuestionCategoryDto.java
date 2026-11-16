package com.kahua.registration.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuestionCategoryDto {
    private UUID id;
    private UUID orgId;
    private String code;
    private String label;
    private String description;
    private Integer sortOrder;
    private Boolean isActive;
    private OffsetDateTime createdAtUtc;
    private OffsetDateTime updatedAtUtc;
}
