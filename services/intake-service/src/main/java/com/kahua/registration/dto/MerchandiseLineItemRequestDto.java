package com.kahua.registration.dto;

import jakarta.validation.constraints.Min;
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
public class MerchandiseLineItemRequestDto {
    @NotNull
    private UUID merchandiseId;
    private String variantLabel;
    @NotNull
    @Min(1)
    private Integer quantity;
}
