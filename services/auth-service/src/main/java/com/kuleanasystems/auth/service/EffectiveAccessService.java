package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.dto.AuthDtos;
import com.kuleanasystems.auth.entity.*;
import com.kuleanasystems.auth.repository.*;
import com.kuleanasystems.security.model.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Computes effective organizations, platform roles, sub-app tiers, and asset grants
 * strictly from Kuleana-native Access Groups and platform admin assignments.
 */
@Service
@RequiredArgsConstructor
public class EffectiveAccessService {

    private final UserAccessGroupRepository userAccessGroupRepo;
    private final AccessGroupRepository accessGroupRepo;
    private final GroupAppAccessRepository groupAppAccessRepo;
    private final GroupAssetPermissionRepository groupAssetPermRepo;
    private final PlatformAdminRepository platformAdminRepo;
    private final OrganizationRepository organizationRepo;
    private final SubAppRepository subAppRepo;
    private final OrgSubAppRepository orgSubAppRepo;

    public record ComputedAccess(
            Set<PlatformRole> platformRoles,
            boolean superAdmin,
            boolean orgAdmin,
            List<AuthDtos.OrganizationSummary> organizations,
            Map<SubApp, AccessTier> appTiers,
            List<AuthDtos.AccessibleAppSummary> accessibleApps,
            List<AssetGrant> assetGrants
    ) {
    }

    @Transactional(readOnly = true)
    public Set<PlatformRole> resolvePlatformRoles(UUID userId) {
        Set<PlatformRole> roles = EnumSet.of(PlatformRole.APP_USER);
        OffsetDateTime now = OffsetDateTime.now();

        for (PlatformAdmin pa : platformAdminRepo.findByUserId(userId)) {
            if (pa.getExpiresAt() == null || pa.getExpiresAt().isAfter(now)) {
                roles.add(PlatformRole.fromString(pa.getRole()));
            }
        }

        List<UUID> groupIds = userAccessGroupRepo.findByUserId(userId).stream()
                .map(UserAccessGroup::getGroupId)
                .toList();
        if (!groupIds.isEmpty()) {
            for (PlatformAdmin pa : platformAdminRepo.findByGroupIdIn(groupIds)) {
                if (pa.getExpiresAt() == null || pa.getExpiresAt().isAfter(now)) {
                    roles.add(PlatformRole.fromString(pa.getRole()));
                }
            }
        }
        return roles;
    }

    @Transactional(readOnly = true)
    public Set<UUID> resolveDirectOrgIds(UUID userId) {
        List<UUID> groupIds = userAccessGroupRepo.findByUserId(userId).stream()
                .map(UserAccessGroup::getGroupId)
                .toList();
        if (groupIds.isEmpty()) {
            return Collections.emptySet();
        }
        Set<UUID> orgIds = new LinkedHashSet<>();
        accessGroupRepo.findAllById(groupIds).stream()
                .filter(g -> Boolean.TRUE.equals(g.getIsActive()) && g.getOrgId() != null)
                .forEach(g -> orgIds.add(g.getOrgId()));

        groupAppAccessRepo.findByGroupIdInAndIsActiveTrue(groupIds).forEach(gaa -> orgIds.add(gaa.getOrgId()));
        return orgIds;
    }

    @Transactional(readOnly = true)
    public List<AuthDtos.OrganizationSummary> resolveAuthorizedOrgs(UUID userId, boolean superAdmin) {
        Set<UUID> directOrgIds = resolveDirectOrgIds(userId);
        List<Organization> orgs = superAdmin
                ? organizationRepo.findAllByOrderByOrgNumberAsc()
                : organizationRepo.findAllById(directOrgIds).stream()
                        .filter(o -> "ACTIVE".equalsIgnoreCase(o.getStatus()))
                        .sorted(Comparator.comparing(Organization::getName, String.CASE_INSENSITIVE_ORDER))
                        .toList();

        return orgs.stream()
                .map(o -> new AuthDtos.OrganizationSummary(
                        o.getId(),
                        o.getOrgNumber(),
                        o.getSlug(),
                        o.getName(),
                        o.getStatus(),
                        Boolean.TRUE.equals(o.getIsDefault()),
                        directOrgIds.contains(o.getId())
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public ComputedAccess compute(UUID userId, UUID activeOrgId) {
        Set<PlatformRole> platformRoles = resolvePlatformRoles(userId);
        boolean superAdmin = platformRoles.contains(PlatformRole.KULE_SUPER_ADMIN);
        List<AuthDtos.OrganizationSummary> orgs = resolveAuthorizedOrgs(userId, superAdmin);

        List<SubAppEntity> releasedApps = subAppRepo.findByIsReleasedTrueOrderByDisplayOrderAsc();
        Map<UUID, SubAppEntity> appById = releasedApps.stream()
                .collect(Collectors.toMap(SubAppEntity::getId, s -> s));

        Map<SubApp, AccessTier> appTiers = new EnumMap<>(SubApp.class);
        List<AuthDtos.AccessibleAppSummary> accessibleApps = new ArrayList<>();
        List<AssetGrant> assetGrants = new ArrayList<>();

        if (activeOrgId != null) {
            Set<UUID> enabledAppIds = orgSubAppRepo.findByOrgIdAndIsEnabledTrue(activeOrgId).stream()
                    .map(OrgSubApp::getSubAppId)
                    .collect(Collectors.toSet());

            List<UUID> groupIds = userAccessGroupRepo.findByUserId(userId).stream()
                    .map(UserAccessGroup::getGroupId)
                    .toList();

            if (!groupIds.isEmpty()) {
                List<GroupAppAccess> groupApps = groupAppAccessRepo.findByGroupIdInAndIsActiveTrue(groupIds).stream()
                        .filter(g -> activeOrgId.equals(g.getOrgId()))
                        .filter(g -> enabledAppIds.contains(g.getSubAppId()))
                        .filter(g -> appById.containsKey(g.getSubAppId()))
                        .toList();

                for (GroupAppAccess gaa : groupApps) {
                    SubAppEntity entity = appById.get(gaa.getSubAppId());
                    Optional<SubApp> canonical = SubApp.findByCode(entity.getCode());
                    if (canonical.isEmpty()) continue;
                    AccessTier tier = AccessTier.fromString(gaa.getBaseTier());
                    appTiers.merge(canonical.get(), tier, EffectiveAccessService::highestTier);
                }

                for (GroupAssetPermission gap : groupAssetPermRepo.findByGroupIdInAndOrgIdAndIsActiveTrue(groupIds, activeOrgId)) {
                    SubAppEntity entity = appById.get(gap.getSubAppId());
                    if (entity == null || !enabledAppIds.contains(entity.getId())) continue;
                    assetGrants.add(new AssetGrant(
                            entity.getCode(),
                            gap.getResourceType(),
                            gap.getResourceId(),
                            AccessLevel.fromString(gap.getAccessLevel())
                    ));
                }
            }

            // Super Admin operating inside an active org gets ORG_ADMIN across enabled released apps
            if (superAdmin) {
                for (SubAppEntity entity : releasedApps) {
                    if (enabledAppIds.contains(entity.getId())) {
                        SubApp.findByCode(entity.getCode())
                                .ifPresent(sa -> appTiers.put(sa, AccessTier.ORG_ADMIN));
                    }
                }
            }

            for (SubAppEntity entity : releasedApps) {
                SubApp.findByCode(entity.getCode()).ifPresent(sa -> {
                    AccessTier tier = appTiers.get(sa);
                    if (tier != null) {
                        accessibleApps.add(new AuthDtos.AccessibleAppSummary(
                                entity.getCode(),
                                entity.getDisplayName(),
                                entity.getBasePath(),
                                tier.name(),
                                entity.getDisplayOrder() != null ? entity.getDisplayOrder() : 0
                        ));
                    }
                });
            }
        } else if (superAdmin) {
            // Platform mode: expose Access Control panel app so Super Admin can manage orgs/apps
            subAppRepo.findByCodeIgnoreCase("access").ifPresent(entity ->
                    accessibleApps.add(new AuthDtos.AccessibleAppSummary(
                            entity.getCode(),
                            entity.getDisplayName(),
                            entity.getBasePath(),
                            AccessTier.ORG_ADMIN.name(),
                            entity.getDisplayOrder() != null ? entity.getDisplayOrder() : 0
                    ))
            );
        }

        boolean orgAdmin = superAdmin || appTiers.get(SubApp.ACCESS) == AccessTier.ORG_ADMIN;
        if (orgAdmin && !superAdmin) {
            platformRoles = EnumSet.copyOf(platformRoles);
            platformRoles.add(PlatformRole.ORG_ADMIN);
        }

        return new ComputedAccess(platformRoles, superAdmin, orgAdmin, orgs, appTiers, accessibleApps, assetGrants);
    }

    @Transactional(readOnly = true)
    public AccessDtos.EffectiveAccessResponse explainForUser(User user, UUID orgId) {
        List<UUID> membershipGroupIds = userAccessGroupRepo.findByUserId(user.getId()).stream()
                .map(UserAccessGroup::getGroupId)
                .toList();
        List<AccessGroup> orgGroups = accessGroupRepo.findAllById(membershipGroupIds).stream()
                .filter(g -> Boolean.TRUE.equals(g.getIsActive()) && (orgId.equals(g.getOrgId()) || g.getOrgId() == null))
                .toList();

        Map<UUID, AccessGroup> groupMap = orgGroups.stream()
                .collect(Collectors.toMap(AccessGroup::getId, g -> g));
        List<AccessDtos.GroupRef> groupRefs = orgGroups.stream()
                .map(g -> new AccessDtos.GroupRef(g.getId(), g.getSlug(), g.getDisplayName(), g.getIdpProvider()))
                .toList();

        Map<UUID, SubAppEntity> allApps = subAppRepo.findAll().stream()
                .collect(Collectors.toMap(SubAppEntity::getId, s -> s));

        Map<String, AccessTier> bestTier = new LinkedHashMap<>();
        Map<String, List<String>> sources = new LinkedHashMap<>();
        List<UUID> activeGroupIds = new ArrayList<>(groupMap.keySet());

        if (!activeGroupIds.isEmpty()) {
            for (GroupAppAccess gaa : groupAppAccessRepo.findByGroupIdInAndIsActiveTrue(activeGroupIds)) {
                if (!orgId.equals(gaa.getOrgId())) continue;
                SubAppEntity app = allApps.get(gaa.getSubAppId());
                if (app == null) continue;
                AccessTier tier = AccessTier.fromString(gaa.getBaseTier());
                bestTier.merge(app.getCode(), tier, EffectiveAccessService::highestTier);
                AccessGroup grp = groupMap.get(gaa.getGroupId());
                if (grp != null) {
                    sources.computeIfAbsent(app.getCode(), k -> new ArrayList<>()).add(grp.getSlug());
                }
            }
        }

        List<AccessDtos.EffectiveAppGrant> appGrants = bestTier.entrySet().stream()
                .map(e -> new AccessDtos.EffectiveAppGrant(
                        e.getKey(),
                        e.getValue().name(),
                        sources.getOrDefault(e.getKey(), List.of()).stream().distinct().toList()
                ))
                .toList();

        List<AccessDtos.EffectiveAssetGrant> assetGrants = activeGroupIds.isEmpty()
                ? List.of()
                : groupAssetPermRepo.findByGroupIdInAndOrgIdAndIsActiveTrue(activeGroupIds, orgId).stream()
                        .map(gap -> {
                            SubAppEntity app = allApps.get(gap.getSubAppId());
                            AccessGroup grp = groupMap.get(gap.getGroupId());
                            return new AccessDtos.EffectiveAssetGrant(
                                    app != null ? app.getCode() : "unknown",
                                    gap.getResourceType(),
                                    gap.getResourceId(),
                                    gap.getAccessLevel(),
                                    grp != null ? grp.getSlug() : "unknown"
                            );
                        })
                        .toList();

        return new AccessDtos.EffectiveAccessResponse(
                user.getId(),
                user.getUsername(),
                orgId,
                groupRefs,
                appGrants,
                assetGrants
        );
    }

    static AccessTier highestTier(AccessTier a, AccessTier b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a == AccessTier.ORG_ADMIN || b == AccessTier.ORG_ADMIN) return AccessTier.ORG_ADMIN;
        if (a == AccessTier.AUDITOR && b == AccessTier.VIEWER) return AccessTier.AUDITOR;
        if (b == AccessTier.AUDITOR && a == AccessTier.VIEWER) return AccessTier.AUDITOR;
        return a.getOperationalRank() >= b.getOperationalRank() ? a : b;
    }
}
