package com.kahua.registration.dto;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminRoleLinkUpdateRequestDto {
    @Size(max = 255)
    private String label;

    private List<UUID> roleIds;

    private Boolean isActive;
}
