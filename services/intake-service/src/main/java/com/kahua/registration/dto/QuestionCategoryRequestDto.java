package com.kahua.registration.dto;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuestionCategoryRequestDto {
    @Size(max = 64)
    private String code;

    @Size(max = 255)
    private String label;

    private String description;

    private Integer sortOrder;

    private Boolean isActive;
}
