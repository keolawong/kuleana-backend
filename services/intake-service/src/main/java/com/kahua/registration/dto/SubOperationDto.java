package com.kahua.registration.dto;

import com.kahua.registration.entity.PayStructureType;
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
public class SubOperationDto {
    private UUID id;
    private UUID formVersionId;
    private String name;
    private String description;
    private Boolean isDefault;
    private Integer sortOrder;
    private PayStructureType payStructureType;
    private Integer flatFeeCents;
    private Integer perEventFeeCents;
    private Integer firstEventFeeCents;
    private Integer additionalEventFeeCents;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
