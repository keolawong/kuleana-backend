package com.kahua.registration.dto;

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
public class RegistrationMerchandiseDto {
    private UUID id;
    private UUID formVersionId;
    private UUID subOperationId;
    private String name;
    private String description;
    private Integer priceCents;
    private String imageUrl;
    private JsonNode variantsJson;
    private Integer maxQuantityPerOrder;
    private Boolean isTaxable;
    private Boolean isActive;
    private Integer sortOrder;
}
