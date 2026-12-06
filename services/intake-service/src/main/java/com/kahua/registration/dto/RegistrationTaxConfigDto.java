package com.kahua.registration.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationTaxConfigDto {
    private UUID id;
    private UUID formVersionId;
    private Boolean eventsTaxEnabled;
    private Integer eventsTaxBps;
    private String eventsTaxLabel;
    private Boolean merchTaxEnabled;
    private Integer merchTaxBps;
    private String merchTaxLabel;
}
