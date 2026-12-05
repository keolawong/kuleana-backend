package com.kahua.registration.dto;

import com.kahua.registration.entity.FeeApplyScope;
import com.kahua.registration.entity.FeeType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminFeeRequestDto {
    private UUID subOperationId;
    @NotBlank
    private String name;
    private String description;
    @NotNull
    private FeeType feeType;
    @Min(0)
    private Integer amountCents;
    @Min(0)
    private Integer percentageBps;
    private FeeApplyScope applyScope;
    private Boolean isActive;
    private Integer sortOrder;
}
