package com.kahua.registration.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubmissionMerchandiseResponseDto {
    private UUID id;
    private UUID merchandiseId;
    private String merchandiseName;
    private UUID subOperationId;
    private String variantLabel;
    private Integer quantity;
    private Integer unitPriceCents;
    private Integer lineTotalCents;
    private Boolean isTaxable;
}
