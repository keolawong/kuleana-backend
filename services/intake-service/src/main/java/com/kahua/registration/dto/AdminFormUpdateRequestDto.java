package com.kahua.registration.dto;

import com.kahua.registration.entity.FormMode;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminFormUpdateRequestDto {
    @NotBlank(message = "Form title is required")
    private String title;

    private String description;

    private String detailsHtml;

    private FormMode formMode;

    @NotBlank(message = "An event or operation must be selected")
    private String externalEventId;

    private String eventTimezone;

    private OffsetDateTime goLiveAtUtc;

    private Boolean isActive;
}
