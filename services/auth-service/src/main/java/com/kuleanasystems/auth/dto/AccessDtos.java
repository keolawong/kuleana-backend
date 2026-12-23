package com.kuleanasystems.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AccessDtos {

    private AccessDtos() {
    }

    // ---- Org Admin ----

    public record OverviewResponse(
            AuthDtos.OrganizationSummary organization,
            long memberCount,
            long groupCount,
            List<SubAppResponse> enabledApps
    ) {
    }

    public record CreateUserRequest(
            @NotBlank String username,
            @NotBlank String password,
            String firstName,
            String lastName,
            String displayName,
            List<UUID> groupIds
    ) {
    }

    public record OrgUserResponse(
            UUID id,
            String username,
            String displayName,
            String status,
            List<GroupRef> groups
    ) {
    }

    public record GroupRef(UUID id, String slug, String displayName, String idpProvider) {
    }

    public record UpdateUserGroupsRequest(@NotNull List<UUID> groupIds) {
    }

    public record EffectiveAccessResponse(
            UUID userId,
            String username,
            UUID orgId,
            List<GroupRef> groups,
            List<EffectiveAppGrant> appGrants,
            List<EffectiveAssetGrant> assetGrants
    ) {
    }

    public record EffectiveAppGrant(
            String subAppCode,
            String effectiveTier,
            List<String> sourceGroupSlugs
    ) {
    }

    public record EffectiveAssetGrant(
            String subAppCode,
            String resourceType,
            UUID resourceId,
            String accessLevel,
            String sourceGroupSlug
    ) {
    }

    public record GroupRequest(
            @NotBlank String slug,
            @NotBlank String displayName,
            String description,
            String idpProvider,
            String externalGroupId,
            Boolean isActive
    ) {
    }

    public record GroupMemberRef(
            UUID id,
            String username,
            String displayName,
            String status
    ) {
    }

    public record GroupAppGrantSummary(
            String subAppCode,
            String subAppDisplayName,
            String baseTier
    ) {
    }

    public record UpdateGroupMembersRequest(@NotNull List<UUID> userIds) {
    }

    public record GroupResponse(
            UUID id,
            UUID orgId,
            String slug,
            String displayName,
            String description,
            String idpProvider,
            String externalGroupId,
            boolean isActive,
            long memberCount,
            List<GroupMemberRef> members,
            List<GroupAppGrantSummary> appGrants
    ) {
        public GroupResponse(
                UUID id,
                UUID orgId,
                String slug,
                String displayName,
                String description,
                String idpProvider,
                String externalGroupId,
                boolean isActive,
                long memberCount
        ) {
            this(id, orgId, slug, displayName, description, idpProvider, externalGroupId,
                    isActive, memberCount, List.of(), List.of());
        }
    }

    public record AppMatrixResponse(
            List<SubAppResponse> subApps,
            List<AppMatrixRow> rows
    ) {
    }

    public record AppMatrixRow(
            UUID groupId,
            String slug,
            String displayName,
            Map<String, String> appTiers
    ) {
    }

    public record AppGrantEntry(
            @NotBlank String subAppCode,
            String baseTier
    ) {
    }

    public record UpdateGroupAppsRequest(@NotNull List<AppGrantEntry> grants) {
    }

    public record AssetPermissionEntry(
            @NotBlank String resourceType,
            UUID resourceId,
            @NotBlank String accessLevel
    ) {
    }

    public record UpdateGroupAssetsRequest(
            @NotBlank String subAppCode,
            @NotNull List<AssetPermissionEntry> permissions
    ) {
    }

    // ---- Super Admin ----

    public record OrganizationRequest(
            @NotBlank String slug,
            @NotBlank String name,
            String description,
            String status,
            Boolean allowPublicRegistration
    ) {
    }

    public record OrganizationDetailResponse(
            UUID id,
            Integer orgNumber,
            String slug,
            String name,
            String description,
            String status,
            boolean isDefault,
            boolean allowPublicRegistration,
            List<String> enabledAppCodes,
            OffsetDateTime createdAt
    ) {
    }

    public record UpdateOrgAppsRequest(@NotNull List<String> enabledAppCodes) {
    }

    public record SubAppResponse(
            UUID id,
            String code,
            String displayName,
            String basePath,
            boolean isReleased,
            int displayOrder,
            boolean isAdminApp
    ) {
        public SubAppResponse(
                UUID id,
                String code,
                String displayName,
                String basePath,
                boolean isReleased,
                int displayOrder
        ) {
            this(id, code, displayName, basePath, isReleased, displayOrder, "access".equalsIgnoreCase(code));
        }
    }

    public record UpdateSubAppRequest(@NotNull Boolean isReleased) {
    }

    public record PlatformAdminRequest(
            UUID userId,
            UUID groupId,
            @NotBlank String role,
            OffsetDateTime expiresAt
    ) {
    }

    public record PlatformAdminResponse(
            UUID id,
            UUID userId,
            String username,
            UUID groupId,
            String groupSlug,
            String role,
            OffsetDateTime grantedAt,
            OffsetDateTime expiresAt
    ) {
    }

    public record AuditLogResponse(
            UUID id,
            OffsetDateTime occurredAt,
            UUID actorUserId,
            String actorUsername,
            String action,
            UUID fromOrgId,
            UUID toOrgId,
            String targetType,
            UUID targetId,
            boolean isSuperAdmin,
            String reason,
            String beforeJson,
            String afterJson
    ) {
    }
}
