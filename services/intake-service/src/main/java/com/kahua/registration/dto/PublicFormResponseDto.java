package com.kahua.registration.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;
import com.kahua.registration.entity.FormMode;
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
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PublicFormResponseDto {
    private UUID id;
    private UUID orgId;
    private String slug;
    private String title;
    private String description;
    private String detailsHtml;
    private FormMode formMode;
    private String externalEventId;
    private UUID tournamentId;
    private String eventTimezone;
    private OffsetDateTime goLiveAtUtc;
    private Boolean isActive;
    private boolean live;
    private Boolean previewAllowed;
    private UUID activeVersionId;
    private Integer activeVersion;
    private Integer publishedVersion;
    private Boolean hasDraft;
    private JsonNode schemaJson;
    private JsonNode logicRulesJson;
    private JsonNode configJson;
    private JsonNode cutoffWindowsJson;
    private List<String> ranks;
    private List<RankCategoryDto> rankCategories;
    private CutoffWindowResultDto activeWindow;
    private List<PublicJobDto> jobs;
    private List<PublicOptionDto> options;
    private List<AgreementTemplateDto> agreements;
    private List<String> activeRoles;
    private String appliedLinkCode;
    private List<RegistrationRoleDto> availableRoles;
    private List<SubOperationDto> subOperations;
    private List<RegistrationFeeDto> fees;
    private List<RegistrationMerchandiseDto> merchandise;
    private RegistrationTaxConfigDto taxConfig;
}
