package com.kahua.registration.dto;

import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminTaxConfigRequestDto {
    private Boolean eventsTaxEnabled;
    @Min(0)
    private Integer eventsTaxBps;
    private String eventsTaxLabel;
    private Boolean merchTaxEnabled;
    @Min(0)
    private Integer merchTaxBps;
    private String merchTaxLabel;
}
