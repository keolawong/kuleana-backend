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
public class RegistrationUserRoleDto {
    private UUID id;
    private UUID orgId;
    private String externalEventId;
    private String accountUserId;
    private UUID roleId;
    private String roleCode;
    private String roleLabel;
    private String assignedByUserId;
    private OffsetDateTime createdAtUtc;
}
