package com.kuleanasystems.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(
            @NotBlank String username,
            @NotBlank String password,
            String captchaToken
    ) {
    }

    public record SwitchOrgRequest(
            @NotNull UUID orgId,
            String reason
    ) {
    }

    public record SecurityQuestionAnswer(
            String question,
            String answer
    ) {
    }

    public record RegisterRequest(
            @NotBlank String username,
            @NotBlank String password,
            @NotBlank String firstName,
            @NotBlank String lastName,
            String appName,
            String organizationSlug,
            String captchaToken,
            List<SecurityQuestionAnswer> securityQuestions
    ) {
    }

    public record RegisterResponse(
            UUID id,
            String username,
            String displayName,
            String status,
            UUID organizationId,
            String message
    ) {
    }

    public record RegistrationConfigResponse(
            String appName,
            String displayTitle,
            String organizationSlug,
            String organizationName,
            boolean requireCaptcha,
            String turnstileSiteKey
    ) {
    }

    public record UserSummary(
            UUID id,
            String username,
            String displayName,
            String firstName,
            String lastName,
            String status
    ) {
    }

    public record OrganizationSummary(
            UUID id,
            Integer orgNumber,
            String slug,
            String name,
            String status,
            boolean isDefault,
            boolean directMember
    ) {
    }

    public record AccessibleAppSummary(
            String code,
            String displayName,
            String basePath,
            String baseTier,
            int displayOrder
    ) {
    }

    public record AssetGrantDto(
            String app,
            String resourceType,
            UUID resourceId,
            String level
    ) {
    }

    public record SessionResponse(
            String accessToken,
            UserSummary user,
            List<OrganizationSummary> organizations,
            UUID activeOrgId,
            boolean actAs,
            String actAsReason,
            boolean isSuperAdmin,
            boolean isOrgAdmin,
            List<String> platformRoles,
            List<AccessibleAppSummary> accessibleApps,
            Map<String, String> appTiers,
            List<AssetGrantDto> resourceGrants
    ) {
    }
}
