package com.kahua.registration.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CancellationRepriceResultDto {
    private int previousEventsOwedCents;
    private int newEventsOwedCents;
    private int refundDeltaCents;
    private PricingBreakdownDto updatedBreakdown;
}
