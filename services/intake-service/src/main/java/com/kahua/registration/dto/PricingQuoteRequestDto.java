package com.kahua.registration.dto;

import jakarta.validation.Valid;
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
public class PricingQuoteRequestDto {
    private List<UUID> selectedOptionIds;
    @Valid
    private List<MerchandiseLineItemRequestDto> merchandiseItems;
    private String participantEmail;
}
