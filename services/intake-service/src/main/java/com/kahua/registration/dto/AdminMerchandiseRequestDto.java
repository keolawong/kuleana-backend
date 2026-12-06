package com.kahua.registration.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminMerchandiseRequestDto {
    private UUID subOperationId;
    @NotBlank
    private String name;
    private String description;
    @NotNull
    @Min(0)
    private Integer priceCents;
    private String imageUrl;
    private JsonNode variantsJson;
    @Min(1)
    private Integer maxQuantityPerOrder;
    private Boolean isTaxable;
    private Boolean isActive;
    private Integer sortOrder;
}
