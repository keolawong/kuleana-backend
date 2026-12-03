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
public class RegistrationRoleDto {
    private UUID id;
    private UUID orgId;
    private String externalEventId;
    private String code;
    private String label;
    private String description;
    private Boolean isDefault;
    private OffsetDateTime createdAtUtc;
    private OffsetDateTime updatedAtUtc;
}
