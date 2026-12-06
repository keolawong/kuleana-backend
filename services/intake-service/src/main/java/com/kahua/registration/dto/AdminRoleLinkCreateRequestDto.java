package com.kahua.registration.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
public class AdminRoleLinkCreateRequestDto {
    @NotBlank
    @Size(max = 64)
    private String linkCode;

    @NotBlank
    @Size(max = 255)
    private String label;

    @NotNull
    private List<UUID> roleIds;

    private Boolean isActive;
}
