package com.kahua.registration.dto;

import com.kahua.registration.entity.PayStructureType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminSubOperationRequestDto {
    @NotBlank
    private String name;
    private String description;
    private Boolean isDefault;
    private Integer sortOrder;
    @NotNull
    private PayStructureType payStructureType;
    @Min(0)
    private Integer flatFeeCents;
    @Min(0)
    private Integer perEventFeeCents;
    @Min(0)
    private Integer firstEventFeeCents;
    @Min(0)
    private Integer additionalEventFeeCents;
}
