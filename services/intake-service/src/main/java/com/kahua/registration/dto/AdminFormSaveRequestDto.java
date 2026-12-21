package com.kahua.registration.dto;

import tools.jackson.databind.JsonNode;
import com.kahua.registration.entity.FormMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminFormSaveRequestDto {
    @NotBlank
    private String title;
    private String slug;
    private String externalEventId;
    private UUID tournamentId;
    private FormMode formMode;
    private String description;
    private String detailsHtml;
    private String eventTimezone;
    private OffsetDateTime goLiveAtUtc;
    private Boolean isActive;

    private JsonNode schemaJson;
    private JsonNode logicRulesJson;
    private JsonNode configJson;
    private JsonNode cutoffWindowsJson;
    private List<String> ranks;
    private List<RankCategoryDto> rankCategories;

    @Valid
    private List<AdminJobCreateRequestDto> jobs;

    @Valid
    private List<AdminOptionCreateRequestDto> options;

    private Boolean publish;
    private Boolean autosave;
    private OffsetDateTime expectedUpdatedAtUtc;
}
