package com.kahua.registration.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TrackingEventBatchRequestDto {
    private String sessionId;

    @NotEmpty
    @Size(max = 50)
    @Valid
    private List<TrackingEventItemRequestDto> events;
}
