package com.kahua.registration.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TrackingFunnelStepDto {
    private String stepId;
    private long enteredCount;
    private long completedCount;
    private long abandonedCount;
    private Long avgDurationMs;
}
