package com.kahua.registration.dto;

import com.kahua.registration.entity.FeeApplyScope;
import com.kahua.registration.entity.FeeType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationFeeDto {
    private UUID id;
    private UUID formVersionId;
    private UUID subOperationId;
    private String name;
    private String description;
    private FeeType feeType;
    private Integer amountCents;
    private Integer percentageBps;
    private FeeApplyScope applyScope;
    private Boolean isActive;
    private Integer sortOrder;
}
