package com.kahua.registration.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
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
public class PublicJobDto {
    private UUID subOperationId;
    private String title;
    private String description;
    private String location;
    private String requirements;
    private Integer sortOrder;
    private Integer minAge;
    private Integer maxAge;
    private String rankSelectionMode;
    private List<String> ranks;
    private List<String> rankClasses;
    private List<RankCategoryDto> rankCategories;
    private List<PublicOptionDto> shifts;

    public String getJobTitle() {
        return this.title;
    }

    public String getJobDescription() {
        return this.description;
    }
}
