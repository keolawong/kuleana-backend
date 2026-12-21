package com.kahua.registration.dto;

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
public class TrackingFunnelSummaryDto {
    private UUID formId;
    private long totalViews;
    private long totalSubmissions;
    private double conversionRate;
    private List<TrackingFunnelStepDto> steps;
    private List<TrackingValidationErrorCountDto> topValidationErrors;
}
