package com.kahua.registration.dto;

import tools.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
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
public class AdminOptionCreateRequestDto {
    private UUID jobId;
    private UUID subOperationId;

    private String externalRefId;

    @NotBlank
    private String optionType;

    @NotBlank
    private String label;

    private JsonNode metadataJson;

    private List<String> visibleToRoles;

    private Integer maxCapacity;

    private Integer sortOrder;

    private String startTime;
    private String endTime;
    private Integer feeCents;
    private String location;
    private String requirements;

    public void setShiftName(String shiftName) {
        if ((this.label == null || this.label.isBlank()) && shiftName != null) {
            this.label = shiftName;
        }
    }

    public String getShiftName() {
        return this.label;
    }
}
