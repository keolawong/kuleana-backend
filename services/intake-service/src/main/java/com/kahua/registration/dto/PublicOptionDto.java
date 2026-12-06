package com.kahua.registration.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;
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
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PublicOptionDto {
    private UUID id;
    private UUID subOperationId;
    private String optionType;
    private String label;
    private String jobTitle;
    private String jobDescription;
    private String shiftName;
    private String startTime;
    private String endTime;
    private String location;
    private String requirements;
    private Integer feeCents;
    private Integer sortOrder;
    private JsonNode metadataJson;
    private List<String> visibleToRoles;
    private Integer maxCapacity;
    private Integer reservedCount;
    private Integer spotsRemaining;
    private Integer minAge;
    private Integer maxAge;
}
