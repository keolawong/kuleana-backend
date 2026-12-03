package com.kahua.registration.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationRoleLinkDto {
    private UUID id;
    private UUID orgId;
    private UUID formId;
    private String linkCode;
    private String label;
    private List<UUID> roleIds;
    private List<String> roleCodes;
    private Boolean isActive;
    private OffsetDateTime createdAtUtc;
}
