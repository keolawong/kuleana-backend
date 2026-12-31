package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.entity.*;
import com.kuleanasystems.auth.repository.*;
import com.kuleanasystems.auth.tracker.AuthTrackerEmitter;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.model.AccessTier;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Platform-scoped Kule Super Admin operations ({@code /api/access/super/*}).
 */
@Service
@RequiredArgsConstructor
public class SuperAccessService {

    private final OrganizationRepository organizationRepo;
    private final SubAppRepository subAppRepo;
    private final OrgSubAppRepository orgSubAppRepo;
    private final AccessGroupRepository accessGroupRepo;
    private final UserAccessGroupRepository userAccessGroupRepo;
    private final GroupAppAccessRepository groupAppAccessRepo;
    private final PlatformAdminRepository platformAdminRepo;
    private final UserRepository userRepo;
    private final UserTokenRevocationChecker tokenRevocationChecker;
    private final AuditLogService auditLogService;
    private final AuthTrackerEmitter trackerEmitter;

    @Transactional(readOnly = true)
    public List<AccessDtos.OrganizationDetailResponse> listOrganizations() {
        Map<UUID, String> appCodeById = new HashMap<>();
        subAppRepo.findAll().forEach(sa -> appCodeById.put(sa.getId(), sa.getCode()));

        return organizationRepo.findAllByOrderByOrgNumberAsc().stream()
                .map(org -> {
                    List<String> enabledCodes = orgSubAppRepo.findByOrgIdAndIsEnabledTrue(org.getId()).stream()
                            .map(osa -> appCodeById.get(osa.getSubAppId()))
                            .filter(Objects::nonNull)
                            .sorted()
                            .toList();
                    return toOrgDetail(org, enabledCodes);
                })
                .toList();
    }

    @Transactional
    public AccessDtos.OrganizationDetailResponse createOrganization(
            OrgContext ctx, AccessDtos.OrganizationRequest req, HttpServletRequest httpReq
    ) {
        String slug = req.slug().trim().toLowerCase();
        if (organizationRepo.existsBySlugIgnoreCase(slug)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Organization slug already exists.");
        }
        String status = normalizeOrgStatus(req.status());
        Organization org = Organization.builder()
                .slug(slug)
                .name(req.name().trim())
                .description(req.description())
                .status(status)
                .allowPublicRegistration(req.allowPublicRegistration() == null || req.allowPublicRegistration())
                .isDefault(false)
                .build();
        org = organizationRepo.save(org);

        // Bootstrap default 'org-admins' group and enable Wave 1 released apps (access + tracker)
        AccessGroup adminGroup = accessGroupRepo.save(AccessGroup.builder()
                .orgId(org.getId())
                .slug("org-admins")
                .displayName(org.getName() + " Admins")
                .description("Organization administrators for " + org.getName())
                .idpProvider("LOCAL")
                .isActive(true)
                .build());

        List<String> enabled = new ArrayList<>();
        for (SubAppEntity sa : subAppRepo.findByIsReleasedTrueOrderByDisplayOrderAsc()) {
            orgSubAppRepo.save(OrgSubApp.builder()
                    .orgId(org.getId())
                    .subAppId(sa.getId())
                    .isEnabled(true)
                    .build());
            groupAppAccessRepo.save(GroupAppAccess.builder()
                    .groupId(adminGroup.getId())
                    .orgId(org.getId())
                    .subAppId(sa.getId())
                    .baseTier(AccessTier.ORG_ADMIN.name())
                    .isActive(true)
                    .createdBy(ctx.userId())
                    .build());
            enabled.add(sa.getCode());
        }

        auditLogService.record(ctx.userId(), ctx.username(), "ORG_CREATE",
                null, org.getId(), "ORGANIZATION", org.getId(), true, null, null,
                Map.of("slug", org.getSlug(), "name", org.getName()), httpReq);
        trackerEmitter.emitOrganizationCreated(org.getId(), ctx.userId(), enabled);

        return toOrgDetail(org, enabled);
    }

    @Transactional
    public AccessDtos.OrganizationDetailResponse updateOrganization(
            OrgContext ctx, UUID orgId, AccessDtos.OrganizationRequest req, HttpServletRequest httpReq
    ) {
        Organization org = organizationRepo.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"));
        String previousStatus = org.getStatus();
        List<String> changedFields = new ArrayList<>();
        String newSlug = req.slug().trim().toLowerCase();
        String newName = req.name().trim();
        if (!Objects.equals(org.getSlug(), newSlug)) {
            changedFields.add("slug");
        }
        if (!Objects.equals(org.getName(), newName)) {
            changedFields.add("name");
        }
        if (!Objects.equals(org.getDescription(), req.description())) {
            changedFields.add("description");
        }
        org.setSlug(newSlug);
        org.setName(newName);
        org.setDescription(req.description());
        if (req.status() != null) {
            String normalizedStatus = normalizeOrgStatus(req.status());
            if (!Objects.equals(org.getStatus(), normalizedStatus)) {
                changedFields.add("status");
            }
            org.setStatus(normalizedStatus);
        }
        if (req.allowPublicRegistration() != null) {
            if (!Objects.equals(org.getAllowPublicRegistration(), req.allowPublicRegistration())) {
                changedFields.add("allowPublicRegistration");
            }
            org.setAllowPublicRegistration(req.allowPublicRegistration());
        }
        org = organizationRepo.save(org);

        Map<UUID, String> appCodeById = new HashMap<>();
        subAppRepo.findAll().forEach(sa -> appCodeById.put(sa.getId(), sa.getCode()));
        List<String> enabledCodes = orgSubAppRepo.findByOrgIdAndIsEnabledTrue(org.getId()).stream()
                .map(osa -> appCodeById.get(osa.getSubAppId()))
                .filter(Objects::nonNull)
                .sorted()
                .toList();

        auditLogService.record(ctx.userId(), ctx.username(), "ORG_UPDATE",
                orgId, orgId, "ORGANIZATION", orgId, true, null, null,
                Map.of("slug", org.getSlug(), "status", org.getStatus()), httpReq);
        trackerEmitter.emitOrganizationUpdated(orgId, ctx.userId(), previousStatus, org.getStatus(), changedFields);

        return toOrgDetail(org, enabledCodes);
    }

    @Transactional
    public void updateOrganizationApps(
            OrgContext ctx, UUID orgId, AccessDtos.UpdateOrgAppsRequest req, HttpServletRequest httpReq
    ) {
        organizationRepo.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"));

        Set<String> enabledSet = new HashSet<>();
        req.enabledAppCodes().forEach(c -> enabledSet.add(c.trim().toLowerCase()));

        for (SubAppEntity sa : subAppRepo.findAll()) {
            boolean shouldEnable = enabledSet.contains(sa.getCode().toLowerCase());
            Optional<OrgSubApp> existing = orgSubAppRepo.findByOrgIdAndSubAppId(orgId, sa.getId());
            if (existing.isPresent()) {
                OrgSubApp osa = existing.get();
                osa.setIsEnabled(shouldEnable);
                orgSubAppRepo.save(osa);
            } else if (shouldEnable) {
                orgSubAppRepo.save(OrgSubApp.builder()
                        .orgId(orgId)
                        .subAppId(sa.getId())
                        .isEnabled(true)
                        .build());
            }
        }

        List<String> sortedEnabled = enabledSet.stream().sorted().toList();
        auditLogService.record(ctx.userId(), ctx.username(), "ORG_APPS_UPDATED",
                orgId, orgId, "ORGANIZATION", orgId, true, null, null,
                Map.of("enabledAppCodes", enabledSet), httpReq);
        trackerEmitter.emitOrganizationAppsUpdated(orgId, ctx.userId(), sortedEnabled);
        trackerEmitter.emitSubAppTierMatrixUpdated(orgId, ctx.userId(), orgId.toString(),
                Map.of("enabledAppCodes", sortedEnabled));
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.SubAppResponse> listSubApps() {
        return subAppRepo.findAllByOrderByDisplayOrderAsc().stream()
                .map(sa -> new AccessDtos.SubAppResponse(
                        sa.getId(), sa.getCode(), sa.getDisplayName(), sa.getBasePath(),
                        Boolean.TRUE.equals(sa.getIsReleased()), sa.getDisplayOrder() != null ? sa.getDisplayOrder() : 0
                ))
                .toList();
    }

    @Transactional
    public AccessDtos.SubAppResponse updateSubApp(
            OrgContext ctx, String code, AccessDtos.UpdateSubAppRequest req, HttpServletRequest httpReq
    ) {
        SubAppEntity sa = subAppRepo.findByCodeIgnoreCase(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sub-app not found: " + code));
        boolean prev = Boolean.TRUE.equals(sa.getIsReleased());
        sa.setIsReleased(req.isReleased());
        sa = subAppRepo.save(sa);

        auditLogService.record(ctx.userId(), ctx.username(), "SUB_APP_RELEASE_TOGGLED",
                null, null, "SUB_APP", sa.getId(), true, null,
                Map.of("code", sa.getCode(), "isReleased", prev),
                Map.of("code", sa.getCode(), "isReleased", sa.getIsReleased()), httpReq);

        return new AccessDtos.SubAppResponse(
                sa.getId(), sa.getCode(), sa.getDisplayName(), sa.getBasePath(),
                Boolean.TRUE.equals(sa.getIsReleased()), sa.getDisplayOrder() != null ? sa.getDisplayOrder() : 0
        );
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.PlatformAdminResponse> listPlatformAdmins() {
        return platformAdminRepo.findAll().stream()
                .map(pa -> {
                    String username = pa.getUserId() != null
                            ? userRepo.findById(pa.getUserId()).map(User::getUsername).orElse(null) : null;
                    String groupSlug = pa.getGroupId() != null
                            ? accessGroupRepo.findById(pa.getGroupId()).map(AccessGroup::getSlug).orElse(null) : null;
                    return new AccessDtos.PlatformAdminResponse(
                            pa.getId(), pa.getUserId(), username, pa.getGroupId(), groupSlug,
                            pa.getRole(), pa.getGrantedAt(), pa.getExpiresAt()
                    );
                })
                .toList();
    }

    @Transactional
    public AccessDtos.PlatformAdminResponse createPlatformAdmin(
            OrgContext ctx, AccessDtos.PlatformAdminRequest req, HttpServletRequest httpReq
    ) {
        boolean hasUser = req.userId() != null;
        boolean hasGroup = req.groupId() != null;
        if (hasUser == hasGroup) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Exactly one of userId or groupId must be supplied.");
        }
        String role = req.role().trim().toUpperCase();
        if (!"KULE_SUPER_ADMIN".equals(role) && !"PLATFORM_AUDITOR".equals(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Role must be KULE_SUPER_ADMIN or PLATFORM_AUDITOR.");
        }

        PlatformAdmin pa = platformAdminRepo.save(PlatformAdmin.builder()
                .userId(req.userId())
                .groupId(req.groupId())
                .role(role)
                .grantedBy(ctx.userId())
                .expiresAt(req.expiresAt())
                .build());

        auditLogService.record(ctx.userId(), ctx.username(), "PLATFORM_ADMIN_GRANTED",
                null, null, "PLATFORM_ADMIN", pa.getId(), true, null, null,
                Map.of("role", role, "userId", String.valueOf(req.userId()), "groupId", String.valueOf(req.groupId())), httpReq);

        String username = pa.getUserId() != null
                ? userRepo.findById(pa.getUserId()).map(User::getUsername).orElse(null) : null;
        String groupSlug = pa.getGroupId() != null
                ? accessGroupRepo.findById(pa.getGroupId()).map(AccessGroup::getSlug).orElse(null) : null;
        return new AccessDtos.PlatformAdminResponse(
                pa.getId(), pa.getUserId(), username, pa.getGroupId(), groupSlug,
                pa.getRole(), pa.getGrantedAt(), pa.getExpiresAt()
        );
    }

    @Transactional
    public void deletePlatformAdmin(OrgContext ctx, UUID id, HttpServletRequest httpReq) {
        PlatformAdmin pa = platformAdminRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Platform admin entry not found"));

        // M3: Self-revoke guard
        if (pa.getUserId() != null && pa.getUserId().equals(ctx.userId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Anti-lockout guard: cannot revoke your own Kule Super Admin entry.");
        }

        // M3: Last KULE_SUPER_ADMIN guard
        if ("KULE_SUPER_ADMIN".equalsIgnoreCase(pa.getRole())) {
            long remainingSuperAdmins = platformAdminRepo.findAll().stream()
                    .filter(other -> !id.equals(other.getId()))
                    .filter(other -> "KULE_SUPER_ADMIN".equalsIgnoreCase(other.getRole()))
                    .count();
            if (remainingSuperAdmins == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Anti-lockout guard: cannot remove the last KULE_SUPER_ADMIN entry.");
            }
        }

        platformAdminRepo.delete(pa);

        // M3: Immediately revoke affected user/group tokens
        if (pa.getUserId() != null) {
            tokenRevocationChecker.revokeAllUserTokens(pa.getUserId());
        } else if (pa.getGroupId() != null) {
            List<UUID> memberIds = userAccessGroupRepo.findByGroupId(pa.getGroupId()).stream()
                    .map(UserAccessGroup::getUserId).toList();
            tokenRevocationChecker.revokeAllUsersInGroup(memberIds);
        }

        auditLogService.record(ctx.userId(), ctx.username(), "PLATFORM_ADMIN_REVOKED",
                null, null, "PLATFORM_ADMIN", id, true, null,
                Map.of("role", pa.getRole()), null, httpReq);
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.GroupResponse> listGlobalGroups() {
        return accessGroupRepo.findByOrgIdIsNullOrderByDisplayNameAsc().stream()
                .map(g -> new AccessDtos.GroupResponse(
                        g.getId(), null, g.getSlug(), g.getDisplayName(), g.getDescription(),
                        g.getIdpProvider(), g.getExternalGroupId(), Boolean.TRUE.equals(g.getIsActive()),
                        userAccessGroupRepo.countByGroupId(g.getId())
                ))
                .toList();
    }

    @Transactional
    public AccessDtos.GroupResponse createGlobalGroup(
            OrgContext ctx, AccessDtos.GroupRequest req, HttpServletRequest httpReq
    ) {
        String slug = req.slug().trim().toLowerCase();
        if (accessGroupRepo.findByOrgIdIsNullAndSlugIgnoreCase(slug).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Global group slug already exists.");
        }
        AccessGroup grp = accessGroupRepo.save(AccessGroup.builder()
                .orgId(null)
                .slug(slug)
                .displayName(req.displayName().trim())
                .description(req.description())
                .idpProvider(normalizeIdp(req.idpProvider()))
                .externalGroupId(blankToNull(req.externalGroupId()))
                .isActive(req.isActive() == null || req.isActive())
                .build());

        auditLogService.record(ctx.userId(), ctx.username(), "GLOBAL_GROUP_CREATE",
                null, null, "GROUP", grp.getId(), true, null, null,
                Map.of("slug", grp.getSlug(), "idpProvider", grp.getIdpProvider()), httpReq);
        trackerEmitter.emitGroupAudit(null, ctx.userId(), "GROUP_CREATED", grp.getId(), null,
                Map.of("idpProvider", grp.getIdpProvider(), "isActive", Boolean.TRUE.equals(grp.getIsActive()), "global", true));

        return new AccessDtos.GroupResponse(
                grp.getId(), null, grp.getSlug(), grp.getDisplayName(), grp.getDescription(),
                grp.getIdpProvider(), grp.getExternalGroupId(), Boolean.TRUE.equals(grp.getIsActive()), 0
        );
    }

    @Transactional
    public AccessDtos.GroupResponse updateGlobalGroup(
            OrgContext ctx, UUID groupId, AccessDtos.GroupRequest req, HttpServletRequest httpReq
    ) {
        AccessGroup grp = accessGroupRepo.findById(groupId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Global group not found"));
        if (grp.getOrgId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a global access group");
        }
        boolean prevActive = Boolean.TRUE.equals(grp.getIsActive());
        String prevIdp = grp.getIdpProvider();
        grp.setSlug(req.slug().trim().toLowerCase());
        grp.setDisplayName(req.displayName().trim());
        grp.setDescription(req.description());
        grp.setIdpProvider(normalizeIdp(req.idpProvider()));
        grp.setExternalGroupId(blankToNull(req.externalGroupId()));
        if (req.isActive() != null) {
            grp.setIsActive(req.isActive());
        }
        grp = accessGroupRepo.save(grp);

        auditLogService.record(ctx.userId(), ctx.username(), "GLOBAL_GROUP_UPDATE",
                null, null, "GROUP", grp.getId(), true, null, null,
                Map.of("slug", grp.getSlug(), "isActive", grp.getIsActive()), httpReq);
        trackerEmitter.emitGroupAudit(null, ctx.userId(), "GROUP_UPDATED", grp.getId(),
                Map.of("idpProvider", prevIdp != null ? prevIdp : "LOCAL", "isActive", prevActive, "global", true),
                Map.of("idpProvider", grp.getIdpProvider(), "isActive", Boolean.TRUE.equals(grp.getIsActive()), "global", true));

        return new AccessDtos.GroupResponse(
                grp.getId(), null, grp.getSlug(), grp.getDisplayName(), grp.getDescription(),
                grp.getIdpProvider(), grp.getExternalGroupId(), Boolean.TRUE.equals(grp.getIsActive()),
                userAccessGroupRepo.countByGroupId(grp.getId())
        );
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.AuditLogResponse> getGlobalAuditLog(int limit) {
        return auditLogService.findAll(limit);
    }

    private static String normalizeOrgStatus(String status) {
        if (status == null || status.isBlank()) return "ACTIVE";
        String upper = status.trim().toUpperCase();
        if (!"ACTIVE".equals(upper) && !"SUSPENDED".equals(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status must be ACTIVE or SUSPENDED");
        }
        return upper;
    }

    private static String normalizeIdp(String idp) {
        if (idp == null || idp.isBlank()) return "LOCAL";
        String upper = idp.trim().toUpperCase();
        if (!"LOCAL".equals(upper) && !"ENTRA_ID".equals(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idpProvider must be LOCAL or ENTRA_ID");
        }
        return upper;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static AccessDtos.OrganizationDetailResponse toOrgDetail(Organization org, List<String> enabledCodes) {
        return new AccessDtos.OrganizationDetailResponse(
                org.getId(), org.getOrgNumber(), org.getSlug(), org.getName(), org.getDescription(),
                org.getStatus(), Boolean.TRUE.equals(org.getIsDefault()),
                Boolean.TRUE.equals(org.getAllowPublicRegistration()), enabledCodes, org.getCreatedAt()
        );
    }
}
