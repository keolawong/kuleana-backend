package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.dto.AuthDtos;
import com.kuleanasystems.auth.entity.*;
import com.kuleanasystems.auth.repository.*;
import com.kuleanasystems.auth.tracker.AuthTrackerEmitter;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Org-Admin operations scoped strictly to {@code ctx.activeOrgId()}.
 * Includes anti-lockout guards preventing removal of the last {@code ORG_ADMIN} on {@code access}.
 */
@Service
@RequiredArgsConstructor
public class OrgAccessService {

    private final OrganizationRepository organizationRepo;
    private final UserRepository userRepo;
    private final SubAppRepository subAppRepo;
    private final OrgSubAppRepository orgSubAppRepo;
    private final AccessGroupRepository accessGroupRepo;
    private final UserAccessGroupRepository userAccessGroupRepo;
    private final GroupAppAccessRepository groupAppAccessRepo;
    private final GroupAssetPermissionRepository groupAssetPermRepo;
    private final EffectiveAccessService effectiveAccessService;
    private final UserTokenRevocationChecker tokenRevocationChecker;
    private final AuditLogService auditLogService;
    private final AuthTrackerEmitter trackerEmitter;
    private final PasswordEncoder passwordEncoder;

    @Transactional(readOnly = true)
    public AccessDtos.OverviewResponse getOverview(OrgContext ctx) {
        UUID orgId = requireOrgId(ctx);
        Organization org = organizationRepo.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"));

        List<AccessGroup> groups = accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId);
        List<UUID> groupIds = groups.stream().map(AccessGroup::getId).toList();
        long memberCount = groupIds.isEmpty() ? 0 : userAccessGroupRepo.findByGroupIdIn(groupIds).stream()
                .map(UserAccessGroup::getUserId).distinct().count();

        List<AccessDtos.SubAppResponse> enabledApps = getEnabledSubApps(orgId);

        return new AccessDtos.OverviewResponse(
                new AuthDtos.OrganizationSummary(
                        org.getId(), org.getOrgNumber(), org.getSlug(), org.getName(),
                        org.getStatus(), Boolean.TRUE.equals(org.getIsDefault()), true
                ),
                memberCount,
                groups.size(),
                enabledApps
        );
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.OrgUserResponse> listUsers(OrgContext ctx) {
        UUID orgId = requireOrgId(ctx);
        List<AccessGroup> groups = accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId);
        Map<UUID, AccessGroup> groupMap = groups.stream().collect(Collectors.toMap(AccessGroup::getId, g -> g));
        if (groupMap.isEmpty()) {
            return List.of();
        }
        List<UserAccessGroup> memberships = userAccessGroupRepo.findByGroupIdIn(groupMap.keySet());
        Map<UUID, List<AccessDtos.GroupRef>> groupsByUser = new HashMap<>();
        for (UserAccessGroup m : memberships) {
            AccessGroup g = groupMap.get(m.getGroupId());
            if (g != null) {
                groupsByUser.computeIfAbsent(m.getUserId(), k -> new ArrayList<>())
                        .add(new AccessDtos.GroupRef(g.getId(), g.getSlug(), g.getDisplayName(), g.getIdpProvider()));
            }
        }
        if (groupsByUser.isEmpty()) {
            return List.of();
        }
        return userRepo.findByIdInOrderByUsernameAsc(groupsByUser.keySet()).stream()
                .map(u -> new AccessDtos.OrgUserResponse(
                        u.getId(), u.getUsername(),
                        u.getDisplayName() != null ? u.getDisplayName() : u.getUsername(),
                        u.getStatus(),
                        groupsByUser.getOrDefault(u.getId(), List.of())
                ))
                .toList();
    }

    @Transactional
    public AccessDtos.OrgUserResponse createUser(OrgContext ctx, AccessDtos.CreateUserRequest req, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        String username = req.username().trim();
        if (userRepo.existsByUsernameIgnoreCase(username)) {
            // M2: Generic conflict message avoids cross-org username enumeration details
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Unable to create user with the requested username.");
        }
        String displayName = (req.displayName() != null && !req.displayName().isBlank())
                ? req.displayName().trim()
                : username;

        User user = User.builder()
                .username(username)
                .passwordHash(passwordEncoder.encode(req.password()))
                .firstName(req.firstName())
                .lastName(req.lastName())
                .displayName(displayName)
                .status("ACTIVE")
                .build();
        user = userRepo.save(user);

        List<UUID> groupIds = req.groupIds() != null ? req.groupIds() : List.of();
        List<AccessDtos.GroupRef> assigned = new ArrayList<>();
        for (UUID gid : groupIds) {
            AccessGroup grp = requireOrgGroup(orgId, gid);
            userAccessGroupRepo.save(UserAccessGroup.builder()
                    .userId(user.getId())
                    .groupId(grp.getId())
                    .assignedBy(ctx.userId())
                    .build());
            assigned.add(new AccessDtos.GroupRef(grp.getId(), grp.getSlug(), grp.getDisplayName(), grp.getIdpProvider()));
        }

        auditLogService.record(ctx.userId(), ctx.username(), "USER_CREATE",
                orgId, orgId, "USER", user.getId(), ctx.superAdmin(), null, null,
                Map.of("username", username, "groupIds", groupIds), httpReq);
        trackerEmitter.emitUserCreated(orgId, user.getId(), ctx.userId(), false, groupIds, "ADMIN_CREATE");
        trackerEmitter.emitUserAccessProvisioned(orgId, user.getId(), ctx.userId(), groupIds, "ADMIN_CREATE");

        return new AccessDtos.OrgUserResponse(user.getId(), user.getUsername(), user.getDisplayName(), user.getStatus(), assigned);
    }

    @Transactional(readOnly = true)
    public AccessDtos.EffectiveAccessResponse getEffectiveAccess(OrgContext ctx, UUID userId) {
        UUID orgId = requireOrgId(ctx);
        User user = requireOrgMember(orgId, userId);
        return effectiveAccessService.explainForUser(user, orgId);
    }

    @Transactional
    public void updateUserGroups(OrgContext ctx, UUID userId, AccessDtos.UpdateUserGroupsRequest req, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        // M2: Target user MUST already belong to active org (prevents cross-org IDOR & forced logout)
        requireOrgMember(orgId, userId);

        List<UUID> orgGroupIds = accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId).stream()
                .map(AccessGroup::getId).toList();

        // Validate every target group belongs to this org
        Set<UUID> targetGroupIds = new LinkedHashSet<>();
        for (UUID gid : req.groupIds()) {
            AccessGroup grp = requireOrgGroup(orgId, gid);
            targetGroupIds.add(grp.getId());
        }

        Set<UUID> currentOrgMemberships = userAccessGroupRepo.findByUserId(userId).stream()
                .map(UserAccessGroup::getGroupId)
                .filter(orgGroupIds::contains)
                .collect(Collectors.toSet());

        // Anti-lockout: prevent removing the last org admin from access
        assertNotLockingOutOrgAdminsOnUserUpdate(orgId, userId, targetGroupIds);

        Set<UUID> toRemove = new HashSet<>(currentOrgMemberships);
        toRemove.removeAll(targetGroupIds);
        if (!toRemove.isEmpty()) {
            userAccessGroupRepo.deleteByUserIdAndGroupIdIn(userId, toRemove);
        }

        Set<UUID> toAdd = new HashSet<>(targetGroupIds);
        toAdd.removeAll(currentOrgMemberships);
        for (UUID gid : toAdd) {
            userAccessGroupRepo.save(UserAccessGroup.builder()
                    .userId(userId)
                    .groupId(gid)
                    .assignedBy(ctx.userId())
                    .build());
        }

        tokenRevocationChecker.revokeAllUserTokens(userId);
        auditLogService.record(ctx.userId(), ctx.username(), "USER_GROUPS_UPDATED",
                orgId, orgId, "USER", userId, ctx.superAdmin(), null,
                Map.of("groupIds", currentOrgMemberships),
                Map.of("groupIds", targetGroupIds), httpReq);
        trackerEmitter.emitUserGroupsUpdated(orgId, userId, ctx.userId(), toAdd, toRemove, targetGroupIds);
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.GroupResponse> listGroups(OrgContext ctx) {
        UUID orgId = requireOrgId(ctx);
        List<AccessGroup> groups = accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId);
        if (groups.isEmpty()) {
            return List.of();
        }
        List<UUID> groupIds = groups.stream().map(AccessGroup::getId).toList();

        // Batch-load members
        List<UserAccessGroup> memberships = userAccessGroupRepo.findByGroupIdIn(groupIds);
        Set<UUID> allUserIds = memberships.stream().map(UserAccessGroup::getUserId).collect(Collectors.toSet());
        Map<UUID, User> usersById = allUserIds.isEmpty()
                ? Map.of()
                : userRepo.findByIdInOrderByUsernameAsc(allUserIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> u));

        Map<UUID, List<AccessDtos.GroupMemberRef>> membersByGroup = new HashMap<>();
        for (UserAccessGroup m : memberships) {
            User u = usersById.get(m.getUserId());
            if (u != null) {
                membersByGroup.computeIfAbsent(m.getGroupId(), k -> new ArrayList<>())
                        .add(new AccessDtos.GroupMemberRef(
                                u.getId(),
                                u.getUsername(),
                                u.getDisplayName() != null ? u.getDisplayName() : u.getUsername(),
                                u.getStatus()
                        ));
            }
        }

        // Batch-load enabled app grants
        Map<UUID, SubAppEntity> appById = subAppRepo.findAll().stream()
                .collect(Collectors.toMap(SubAppEntity::getId, s -> s));
        Map<UUID, List<AccessDtos.GroupAppGrantSummary>> grantsByGroup = new HashMap<>();
        for (GroupAppAccess gaa : groupAppAccessRepo.findByOrgIdAndIsActiveTrue(orgId)) {
            SubAppEntity sa = appById.get(gaa.getSubAppId());
            if (sa == null) continue;
            grantsByGroup.computeIfAbsent(gaa.getGroupId(), k -> new ArrayList<>())
                    .add(new AccessDtos.GroupAppGrantSummary(sa.getCode(), sa.getDisplayName(), gaa.getBaseTier()));
        }

        return groups.stream()
                .map(g -> {
                    List<AccessDtos.GroupMemberRef> members = membersByGroup.getOrDefault(g.getId(), List.of());
                    members = members.stream()
                            .sorted(Comparator.comparing(AccessDtos.GroupMemberRef::username, String.CASE_INSENSITIVE_ORDER))
                            .toList();
                    List<AccessDtos.GroupAppGrantSummary> grants = grantsByGroup.getOrDefault(g.getId(), List.of());
                    grants = grants.stream()
                            .sorted(Comparator.comparing(AccessDtos.GroupAppGrantSummary::subAppCode))
                            .toList();
                    return new AccessDtos.GroupResponse(
                            g.getId(), g.getOrgId(), g.getSlug(), g.getDisplayName(),
                            g.getDescription(), g.getIdpProvider(), g.getExternalGroupId(),
                            Boolean.TRUE.equals(g.getIsActive()), members.size(), members, grants
                    );
                })
                .toList();
    }

    @Transactional
    public void updateGroupMembers(
            OrgContext ctx,
            UUID groupId,
            AccessDtos.UpdateGroupMembersRequest req,
            HttpServletRequest httpReq
    ) {
        UUID orgId = requireOrgId(ctx);
        AccessGroup group = requireOrgGroup(orgId, groupId);

        Set<UUID> targetUserIds = new LinkedHashSet<>(req.userIds());
        for (UUID uid : targetUserIds) {
            User u = userRepo.findById(uid)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found: " + uid));
            if (!"ACTIVE".equalsIgnoreCase(u.getStatus())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Only ACTIVE users can be assigned to a group.");
            }
        }

        Set<UUID> currentUserIds = userAccessGroupRepo.findByGroupId(groupId).stream()
                .map(UserAccessGroup::getUserId)
                .collect(Collectors.toSet());

        Set<UUID> toRemove = new HashSet<>(currentUserIds);
        toRemove.removeAll(targetUserIds);

        // Anti-lockout guard if removing members from an active ORG_ADMIN group on access
        if (!toRemove.isEmpty()) {
            assertNotLockingOutOrgAdminsOnGroupMemberUpdate(orgId, group, targetUserIds);
            for (UUID removedUid : toRemove) {
                userAccessGroupRepo.deleteByUserIdAndGroupIdIn(removedUid, List.of(groupId));
            }
            tokenRevocationChecker.revokeAllUsersInGroup(toRemove);
        }

        Set<UUID> toAdd = new HashSet<>(targetUserIds);
        toAdd.removeAll(currentUserIds);
        for (UUID addedUid : toAdd) {
            userAccessGroupRepo.save(UserAccessGroup.builder()
                    .userId(addedUid)
                    .groupId(groupId)
                    .assignedBy(ctx.userId())
                    .build());
        }

        auditLogService.record(ctx.userId(), ctx.username(), "GROUP_MEMBERS_UPDATED",
                orgId, orgId, "GROUP", groupId, ctx.superAdmin(), null,
                Map.of("userIds", currentUserIds),
                Map.of("userIds", targetUserIds), httpReq);
        for (UUID addedUid : toAdd) {
            trackerEmitter.emitUserGroupsUpdated(orgId, addedUid, ctx.userId(), List.of(groupId), List.of(), null);
        }
        for (UUID removedUid : toRemove) {
            trackerEmitter.emitUserGroupsUpdated(orgId, removedUid, ctx.userId(), List.of(), List.of(groupId), null);
        }
    }

    @Transactional
    public List<AccessDtos.GroupResponse> createStarterGroups(OrgContext ctx, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        Organization org = organizationRepo.findById(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"));

        List<AccessDtos.SubAppResponse> enabledApps = getEnabledSubApps(orgId);
        List<AccessDtos.SubAppResponse> businessApps = enabledApps.stream()
                .filter(sa -> !sa.isAdminApp())
                .toList();

        List<String> created = new ArrayList<>();

        // 1. org-admins
        if (accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "org-admins").isEmpty()) {
            AccessGroup admins = accessGroupRepo.save(AccessGroup.builder()
                    .orgId(orgId).slug("org-admins")
                    .displayName(org.getName() + " Admins")
                    .description("Manage people, groups, and access for " + org.getName())
                    .idpProvider("LOCAL").isActive(true).build());
            subAppRepo.findByCodeIgnoreCase("access").ifPresent(accessApp ->
                    groupAppAccessRepo.save(GroupAppAccess.builder()
                            .groupId(admins.getId()).orgId(orgId).subAppId(accessApp.getId())
                            .baseTier(AccessTier.ORG_ADMIN.name()).isActive(true).createdBy(ctx.userId()).build()));
            for (AccessDtos.SubAppResponse ba : businessApps) {
                groupAppAccessRepo.save(GroupAppAccess.builder()
                        .groupId(admins.getId()).orgId(orgId).subAppId(ba.id())
                        .baseTier(AccessTier.MANAGER.name()).isActive(true).createdBy(ctx.userId()).build());
            }
            created.add("org-admins");
        }

        // 2. staff
        if (accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "staff").isEmpty()) {
            AccessGroup staff = accessGroupRepo.save(AccessGroup.builder()
                    .orgId(orgId).slug("staff")
                    .displayName(org.getName() + " Staff")
                    .description("Day-to-day operational access for " + org.getName())
                    .idpProvider("LOCAL").isActive(true).build());
            for (AccessDtos.SubAppResponse ba : businessApps) {
                groupAppAccessRepo.save(GroupAppAccess.builder()
                        .groupId(staff.getId()).orgId(orgId).subAppId(ba.id())
                        .baseTier(AccessTier.OPERATOR.name()).isActive(true).createdBy(ctx.userId()).build());
            }
            created.add("staff");
        }

        // 3. viewers
        if (accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "viewers").isEmpty()) {
            AccessGroup viewers = accessGroupRepo.save(AccessGroup.builder()
                    .orgId(orgId).slug("viewers")
                    .displayName(org.getName() + " Viewers")
                    .description("Read-only access for " + org.getName())
                    .idpProvider("LOCAL").isActive(true).build());
            for (AccessDtos.SubAppResponse ba : businessApps) {
                groupAppAccessRepo.save(GroupAppAccess.builder()
                        .groupId(viewers.getId()).orgId(orgId).subAppId(ba.id())
                        .baseTier(AccessTier.VIEWER.name()).isActive(true).createdBy(ctx.userId()).build());
            }
            created.add("viewers");
        }

        if (!created.isEmpty()) {
            auditLogService.record(ctx.userId(), ctx.username(), "STARTER_GROUPS_CREATED",
                    orgId, orgId, "ORGANIZATION", orgId, ctx.superAdmin(), null, null,
                    Map.of("createdSlugs", created), httpReq);
        }

        return listGroups(ctx);
    }

    @Transactional
    public AccessDtos.GroupResponse createGroup(OrgContext ctx, AccessDtos.GroupRequest req, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        String slug = req.slug().trim().toLowerCase();
        if (accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, slug).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Access group slug already exists in this organization.");
        }
        String idp = normalizeIdp(req.idpProvider());
        String externalGroupId = blankToNull(req.externalGroupId());
        // S6: Only Kule Super Admin may bind Entra/external group IDs
        if (externalGroupId != null && !ctx.superAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only Kule Super Admin may assign externalGroupId mappings.");
        }
        AccessGroup grp = AccessGroup.builder()
                .orgId(orgId)
                .slug(slug)
                .displayName(req.displayName().trim())
                .description(req.description())
                .idpProvider(idp)
                .externalGroupId(externalGroupId)
                .isActive(req.isActive() == null || req.isActive())
                .build();
        grp = accessGroupRepo.save(grp);
        auditLogService.record(ctx.userId(), ctx.username(), "GROUP_CREATE",
                orgId, orgId, "GROUP", grp.getId(), ctx.superAdmin(), null, null,
                Map.of("slug", grp.getSlug(), "displayName", grp.getDisplayName()), httpReq);
        trackerEmitter.emitGroupAudit(orgId, ctx.userId(), "GROUP_CREATED", grp.getId(), null,
                Map.of("idpProvider", grp.getIdpProvider(), "isActive", Boolean.TRUE.equals(grp.getIsActive())));
        return toGroupResponse(grp, 0);
    }

    @Transactional
    public AccessDtos.GroupResponse updateGroup(OrgContext ctx, UUID groupId, AccessDtos.GroupRequest req, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        AccessGroup grp = requireOrgGroup(orgId, groupId);

        // M3: Run anti-lockout guard when deactivating an active ORG_ADMIN group
        if (Boolean.FALSE.equals(req.isActive()) && Boolean.TRUE.equals(grp.getIsActive())) {
            assertNotLockingOutOrgAdminsOnGroupChange(orgId, groupId, null);
        }

        String requestedExternalId = blankToNull(req.externalGroupId());
        // S6: Only Kule Super Admin may set or change externalGroupId
        if (!Objects.equals(requestedExternalId, grp.getExternalGroupId()) && !ctx.superAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only Kule Super Admin may modify externalGroupId mappings.");
        }

        boolean prevActive = Boolean.TRUE.equals(grp.getIsActive());
        String prevIdp = grp.getIdpProvider();
        grp.setSlug(req.slug().trim().toLowerCase());
        grp.setDisplayName(req.displayName().trim());
        grp.setDescription(req.description());
        grp.setIdpProvider(normalizeIdp(req.idpProvider()));
        grp.setExternalGroupId(requestedExternalId);
        if (req.isActive() != null) {
            grp.setIsActive(req.isActive());
        }
        grp = accessGroupRepo.save(grp);
        auditLogService.record(ctx.userId(), ctx.username(), "GROUP_UPDATE",
                orgId, orgId, "GROUP", grp.getId(), ctx.superAdmin(), null, null,
                Map.of("slug", grp.getSlug(), "isActive", grp.getIsActive()), httpReq);
        trackerEmitter.emitGroupAudit(orgId, ctx.userId(), "GROUP_UPDATED", grp.getId(),
                Map.of("idpProvider", prevIdp != null ? prevIdp : "LOCAL", "isActive", prevActive),
                Map.of("idpProvider", grp.getIdpProvider(), "isActive", Boolean.TRUE.equals(grp.getIsActive())));
        return toGroupResponse(grp, userAccessGroupRepo.countByGroupId(grp.getId()));
    }

    @Transactional
    public void deleteGroup(OrgContext ctx, UUID groupId, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        AccessGroup grp = requireOrgGroup(orgId, groupId);

        assertNotLockingOutOrgAdminsOnGroupChange(orgId, groupId, null);

        List<UUID> memberIds = userAccessGroupRepo.findByGroupId(groupId).stream()
                .map(UserAccessGroup::getUserId).toList();
        accessGroupRepo.delete(grp);
        tokenRevocationChecker.revokeAllUsersInGroup(memberIds);

        auditLogService.record(ctx.userId(), ctx.username(), "GROUP_DELETE",
                orgId, orgId, "GROUP", groupId, ctx.superAdmin(), null,
                Map.of("slug", grp.getSlug()), null, httpReq);
        trackerEmitter.emitGroupAudit(orgId, ctx.userId(), "GROUP_DELETED", groupId,
                Map.of("isActive", Boolean.TRUE.equals(grp.getIsActive())), null);
    }

    @Transactional(readOnly = true)
    public AccessDtos.AppMatrixResponse getAppMatrix(OrgContext ctx) {
        UUID orgId = requireOrgId(ctx);
        List<AccessDtos.SubAppResponse> subApps = getEnabledSubApps(orgId);
        Map<UUID, String> codeById = subApps.stream()
                .collect(Collectors.toMap(AccessDtos.SubAppResponse::id, AccessDtos.SubAppResponse::code));

        List<AccessGroup> groups = accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId);
        List<GroupAppAccess> allGrants = groupAppAccessRepo.findByOrgIdAndIsActiveTrue(orgId);
        Map<UUID, Map<String, String>> tiersByGroup = new HashMap<>();
        for (GroupAppAccess gaa : allGrants) {
            String code = codeById.get(gaa.getSubAppId());
            if (code != null) {
                tiersByGroup.computeIfAbsent(gaa.getGroupId(), k -> new LinkedHashMap<>())
                        .put(code, gaa.getBaseTier());
            }
        }

        List<AccessDtos.AppMatrixRow> rows = groups.stream()
                .map(g -> new AccessDtos.AppMatrixRow(
                        g.getId(), g.getSlug(), g.getDisplayName(),
                        tiersByGroup.getOrDefault(g.getId(), Map.of())
                ))
                .toList();
        return new AccessDtos.AppMatrixResponse(subApps, rows);
    }

    @Transactional
    public void updateGroupApps(OrgContext ctx, UUID groupId, AccessDtos.UpdateGroupAppsRequest req, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        requireOrgGroup(orgId, groupId);

        Map<String, AccessTier> requestedAccessTierByCode = new HashMap<>();
        for (AccessDtos.AppGrantEntry entry : req.grants()) {
            if (entry.baseTier() != null && !entry.baseTier().isBlank()) {
                AccessTier tier = AccessTier.fromString(entry.baseTier());
                requestedAccessTierByCode.put(entry.subAppCode().trim().toLowerCase(), tier);
            }
        }

        AccessTier newAccessTier = requestedAccessTierByCode.get("access");
        assertNotLockingOutOrgAdminsOnGroupChange(orgId, groupId, newAccessTier);

        groupAppAccessRepo.deleteByGroupIdAndOrgId(groupId, orgId);
        for (Map.Entry<String, AccessTier> e : requestedAccessTierByCode.entrySet()) {
            SubAppEntity subApp = subAppRepo.findByCodeIgnoreCase(e.getKey())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown sub-app: " + e.getKey()));
            groupAppAccessRepo.save(GroupAppAccess.builder()
                    .groupId(groupId)
                    .orgId(orgId)
                    .subAppId(subApp.getId())
                    .baseTier(e.getValue().name())
                    .isActive(true)
                    .createdBy(ctx.userId())
                    .build());
        }

        List<UUID> memberIds = userAccessGroupRepo.findByGroupId(groupId).stream()
                .map(UserAccessGroup::getUserId).toList();
        tokenRevocationChecker.revokeAllUsersInGroup(memberIds);

        auditLogService.record(ctx.userId(), ctx.username(), "GROUP_APPS_UPDATED",
                orgId, orgId, "GROUP", groupId, ctx.superAdmin(), null, null, requestedAccessTierByCode, httpReq);
        Map<String, Object> tierMatrix = new LinkedHashMap<>();
        requestedAccessTierByCode.forEach((k, v) -> tierMatrix.put(k, v.name()));
        trackerEmitter.emitSubAppTierMatrixUpdated(orgId, ctx.userId(), groupId.toString(), tierMatrix);
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.AssetPermissionEntry> getGroupAssets(OrgContext ctx, UUID groupId, String appCode) {
        UUID orgId = requireOrgId(ctx);
        requireOrgGroup(orgId, groupId);
        SubAppEntity subApp = subAppRepo.findByCodeIgnoreCase(appCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown sub-app: " + appCode));

        return groupAssetPermRepo.findByGroupIdAndOrgIdAndSubAppIdAndIsActiveTrue(groupId, orgId, subApp.getId())
                .stream()
                .map(p -> new AccessDtos.AssetPermissionEntry(p.getResourceType(), p.getResourceId(), p.getAccessLevel()))
                .toList();
    }

    @Transactional
    public void updateGroupAssets(OrgContext ctx, UUID groupId, AccessDtos.UpdateGroupAssetsRequest req, HttpServletRequest httpReq) {
        UUID orgId = requireOrgId(ctx);
        requireOrgGroup(orgId, groupId);
        SubAppEntity subApp = subAppRepo.findByCodeIgnoreCase(req.subAppCode())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown sub-app: " + req.subAppCode()));

        groupAssetPermRepo.deleteByGroupIdAndOrgIdAndSubAppId(groupId, orgId, subApp.getId());
        for (AccessDtos.AssetPermissionEntry p : req.permissions()) {
            AccessLevel level = AccessLevel.fromString(p.accessLevel());
            groupAssetPermRepo.save(GroupAssetPermission.builder()
                    .groupId(groupId)
                    .orgId(orgId)
                    .subAppId(subApp.getId())
                    .resourceType(p.resourceType().trim().toUpperCase())
                    .resourceId(p.resourceId())
                    .accessLevel(level.name())
                    .isActive(true)
                    .createdBy(ctx.userId())
                    .build());
        }

        List<UUID> memberIds = userAccessGroupRepo.findByGroupId(groupId).stream()
                .map(UserAccessGroup::getUserId).toList();
        tokenRevocationChecker.revokeAllUsersInGroup(memberIds);

        auditLogService.record(ctx.userId(), ctx.username(), "GROUP_ASSETS_UPDATED",
                orgId, orgId, "GROUP", groupId, ctx.superAdmin(), null, null, req.permissions(), httpReq);
        trackerEmitter.emitAssetPermissionUpdated(orgId, ctx.userId(), groupId, subApp.getCode(), req.permissions().size());
    }

    @Transactional(readOnly = true)
    public List<AccessDtos.AuditLogResponse> getAuditLog(OrgContext ctx, int limit) {
        return auditLogService.findByOrg(requireOrgId(ctx), limit);
    }

    private void assertNotLockingOutOrgAdminsOnGroupChange(UUID orgId, UUID groupId, AccessTier newAccessTier) {
        if (newAccessTier == AccessTier.ORG_ADMIN) {
            return;
        }
        Optional<SubAppEntity> accessApp = subAppRepo.findByCodeIgnoreCase("access");
        if (accessApp.isEmpty()) return;

        List<GroupAppAccess> adminGrants = groupAppAccessRepo
                .findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessApp.get().getId()).stream()
                .filter(g -> AccessTier.ORG_ADMIN.name().equals(g.getBaseTier()))
                .toList();

        boolean targetWasAdmin = adminGrants.stream().anyMatch(g -> groupId.equals(g.getGroupId()));
        if (!targetWasAdmin) {
            return;
        }

        // M3: Count only OTHER active ORG_ADMIN groups that have at least one ACTIVE member
        List<UUID> otherAdminGroupIds = adminGrants.stream()
                .map(GroupAppAccess::getGroupId)
                .filter(id -> !groupId.equals(id))
                .distinct()
                .toList();

        boolean hasActiveFallbackAdmin = otherAdminGroupIds.stream()
                .map(accessGroupRepo::findById)
                .flatMap(Optional::stream)
                .filter(g -> Boolean.TRUE.equals(g.getIsActive()))
                .anyMatch(g -> hasActiveMember(g.getId()));

        if (!hasActiveFallbackAdmin) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Anti-lockout guard: cannot remove or deactivate the last active Access Control admin group with active members.");
        }
    }

    private void assertNotLockingOutOrgAdminsOnUserUpdate(UUID orgId, UUID userId, Set<UUID> targetGroupIds) {
        Optional<SubAppEntity> accessApp = subAppRepo.findByCodeIgnoreCase("access");
        if (accessApp.isEmpty()) return;

        Set<UUID> adminGroupIds = groupAppAccessRepo
                .findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessApp.get().getId()).stream()
                .filter(g -> AccessTier.ORG_ADMIN.name().equals(g.getBaseTier()))
                .map(GroupAppAccess::getGroupId)
                .filter(gid -> accessGroupRepo.findById(gid).map(g -> Boolean.TRUE.equals(g.getIsActive())).orElse(false))
                .collect(Collectors.toSet());
        if (adminGroupIds.isEmpty()) return;

        // If user remains in at least one active admin group, safe
        if (targetGroupIds.stream().anyMatch(adminGroupIds::contains)) {
            return;
        }

        // M3: Check if any OTHER ACTIVE user belongs to an active org admin group
        boolean otherActiveAdminExists = userAccessGroupRepo.findByGroupIdIn(adminGroupIds).stream()
                .map(UserAccessGroup::getUserId)
                .filter(id -> !userId.equals(id))
                .distinct()
                .anyMatch(this::isUserActive);
        if (!otherActiveAdminExists) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Anti-lockout guard: cannot remove the last Organization Admin from this organization.");
        }
    }

    private void assertNotLockingOutOrgAdminsOnGroupMemberUpdate(UUID orgId, AccessGroup group, Set<UUID> targetUserIds) {
        if (!Boolean.TRUE.equals(group.getIsActive())) {
            return;
        }
        Optional<SubAppEntity> accessApp = subAppRepo.findByCodeIgnoreCase("access");
        if (accessApp.isEmpty()) return;

        Set<UUID> adminGroupIds = groupAppAccessRepo
                .findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessApp.get().getId()).stream()
                .filter(g -> AccessTier.ORG_ADMIN.name().equals(g.getBaseTier()))
                .map(GroupAppAccess::getGroupId)
                .filter(gid -> accessGroupRepo.findById(gid).map(g -> Boolean.TRUE.equals(g.getIsActive())).orElse(false))
                .collect(Collectors.toSet());

        if (!adminGroupIds.contains(group.getId())) {
            return;
        }

        // Safe if this group keeps at least one active member
        if (targetUserIds.stream().anyMatch(this::isUserActive)) {
            return;
        }

        // Safe if another active ORG_ADMIN group has at least one active member
        boolean otherAdminExists = adminGroupIds.stream()
                .filter(id -> !group.getId().equals(id))
                .anyMatch(this::hasActiveMember);
        if (!otherAdminExists) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Anti-lockout guard: cannot remove the last active Organization Admin from this organization.");
        }
    }

    private boolean hasActiveMember(UUID groupId) {
        return userAccessGroupRepo.findByGroupId(groupId).stream()
                .map(UserAccessGroup::getUserId)
                .anyMatch(this::isUserActive);
    }

    private boolean isUserActive(UUID userId) {
        return userRepo.findById(userId)
                .map(u -> "ACTIVE".equalsIgnoreCase(u.getStatus()))
                .orElse(false);
    }

    private User requireOrgMember(UUID orgId, UUID userId) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        List<UUID> orgGroupIds = accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId).stream()
                .map(AccessGroup::getId).toList();
        boolean isMember = !orgGroupIds.isEmpty() && userAccessGroupRepo.findByUserId(userId).stream()
                .anyMatch(m -> orgGroupIds.contains(m.getGroupId()));
        if (!isMember) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found in active organization");
        }
        return user;
    }

    private List<AccessDtos.SubAppResponse> getEnabledSubApps(UUID orgId) {
        Set<UUID> enabledIds = orgSubAppRepo.findByOrgIdAndIsEnabledTrue(orgId).stream()
                .map(OrgSubApp::getSubAppId).collect(Collectors.toSet());
        return subAppRepo.findByIsReleasedTrueOrderByDisplayOrderAsc().stream()
                .filter(sa -> enabledIds.contains(sa.getId()))
                .map(sa -> new AccessDtos.SubAppResponse(
                        sa.getId(), sa.getCode(), sa.getDisplayName(), sa.getBasePath(),
                        Boolean.TRUE.equals(sa.getIsReleased()), sa.getDisplayOrder() != null ? sa.getDisplayOrder() : 0
                ))
                .toList();
    }

    private UUID requireOrgId(OrgContext ctx) {
        if (ctx == null || ctx.activeOrgId() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Active organization context is required.");
        }
        return ctx.activeOrgId();
    }

    private AccessGroup requireOrgGroup(UUID orgId, UUID groupId) {
        AccessGroup grp = accessGroupRepo.findById(groupId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Access group not found"));
        if (!orgId.equals(grp.getOrgId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access group does not belong to active organization");
        }
        return grp;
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

    private static AccessDtos.GroupResponse toGroupResponse(AccessGroup g, long memberCount) {
        return new AccessDtos.GroupResponse(
                g.getId(), g.getOrgId(), g.getSlug(), g.getDisplayName(),
                g.getDescription(), g.getIdpProvider(), g.getExternalGroupId(),
                Boolean.TRUE.equals(g.getIsActive()), memberCount
        );
    }
}
