package com.kahua.registration.dto;

import jakarta.validation.Valid;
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
public class AdminJobCreateRequestDto {
    private UUID id;
    private UUID subOperationId;

    @NotBlank
    private String title;

    private String description;
    private String location;
    private String requirements;
    private Integer sortOrder;
    private String externalJobRef;
    private Integer minAge;
    private Integer maxAge;
    private String rankSelectionMode;
    private List<String> ranks;
    private List<String> rankClasses;
    private List<RankCategoryDto> rankCategories;

    @Valid
    private List<AdminOptionCreateRequestDto> shifts;

    public void setJobTitle(String jobTitle) {
        if ((this.title == null || this.title.isBlank()) && jobTitle != null) {
            this.title = jobTitle;
        }
    }

    public String getJobTitle() {
        return this.title;
    }

    public void setJobDescription(String jobDescription) {
        if (this.description == null && jobDescription != null) {
            this.description = jobDescription;
        }
    }

    public String getJobDescription() {
        return this.description;
    }
}
