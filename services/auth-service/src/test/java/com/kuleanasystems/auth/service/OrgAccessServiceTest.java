package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.entity.AccessGroup;
import com.kuleanasystems.auth.entity.GroupAppAccess;
import com.kuleanasystems.auth.entity.SubAppEntity;
import com.kuleanasystems.auth.entity.User;
import com.kuleanasystems.auth.entity.UserAccessGroup;
import com.kuleanasystems.auth.repository.*;
import com.kuleanasystems.auth.tracker.AuthTrackerEmitter;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrgAccessServiceTest {

    private OrganizationRepository orgRepo;
    private UserRepository userRepo;
    private SubAppRepository subAppRepo;
    private OrgSubAppRepository orgSubAppRepo;
    private AccessGroupRepository accessGroupRepo;
    private UserAccessGroupRepository userAccessGroupRepo;
    private GroupAppAccessRepository groupAppAccessRepo;
    private GroupAssetPermissionRepository groupAssetPermRepo;
    private AuthTrackerEmitter trackerEmitter;
    private OrgAccessService service;

    @BeforeEach
    void setUp() {
        orgRepo = mock(OrganizationRepository.class);
        userRepo = mock(UserRepository.class);
        subAppRepo = mock(SubAppRepository.class);
        orgSubAppRepo = mock(OrgSubAppRepository.class);
        accessGroupRepo = mock(AccessGroupRepository.class);
        userAccessGroupRepo = mock(UserAccessGroupRepository.class);
        groupAppAccessRepo = mock(GroupAppAccessRepository.class);
        groupAssetPermRepo = mock(GroupAssetPermissionRepository.class);
        trackerEmitter = mock(AuthTrackerEmitter.class);
        service = new OrgAccessService(
                orgRepo, userRepo, subAppRepo, orgSubAppRepo,
                accessGroupRepo, userAccessGroupRepo, groupAppAccessRepo, groupAssetPermRepo,
                mock(EffectiveAccessService.class), mock(UserTokenRevocationChecker.class),
                mock(AuditLogService.class), trackerEmitter, new BCryptPasswordEncoder()
        );
    }

    @Test
    void antiLockoutPreventsDeletingLastOrgAdminGroup() {
        UUID orgId = UUID.randomUUID();
        UUID adminGroupId = UUID.randomUUID();
        UUID accessAppId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(UUID.randomUUID(), "admin", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        when(accessGroupRepo.findById(adminGroupId)).thenReturn(Optional.of(
                AccessGroup.builder().id(adminGroupId).orgId(orgId).slug("org-admins").isActive(true).build()
        ));
        when(subAppRepo.findByCodeIgnoreCase("access")).thenReturn(Optional.of(
                SubAppEntity.builder().id(accessAppId).code("access").displayName("Access Control").build()
        ));
        when(groupAppAccessRepo.findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessAppId)).thenReturn(List.of(
                GroupAppAccess.builder().groupId(adminGroupId).orgId(orgId).subAppId(accessAppId)
                        .baseTier("ORG_ADMIN").isActive(true).build()
        ));

        assertThatThrownBy(() -> service.deleteGroup(ctx, adminGroupId, new MockHttpServletRequest()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Anti-lockout");
    }

    @Test
    void antiLockoutPreventsRemovingLastOrgAdminUser() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID adminGroupId = UUID.randomUUID();
        UUID accessAppId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(userId, "admin", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        when(userRepo.findById(userId)).thenReturn(Optional.of(User.builder().id(userId).username("admin").build()));
        AccessGroup adminGroup = AccessGroup.builder().id(adminGroupId).orgId(orgId).slug("org-admins").isActive(true).build();
        when(accessGroupRepo.findById(adminGroupId)).thenReturn(Optional.of(adminGroup));
        when(accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId)).thenReturn(List.of(adminGroup));
        when(userAccessGroupRepo.findByUserId(userId)).thenReturn(List.of(
                UserAccessGroup.builder().userId(userId).groupId(adminGroupId).build()
        ));
        when(subAppRepo.findByCodeIgnoreCase("access")).thenReturn(Optional.of(
                SubAppEntity.builder().id(accessAppId).code("access").build()
        ));
        when(groupAppAccessRepo.findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessAppId)).thenReturn(List.of(
                GroupAppAccess.builder().groupId(adminGroupId).orgId(orgId).subAppId(accessAppId)
                        .baseTier("ORG_ADMIN").isActive(true).build()
        ));
        when(userAccessGroupRepo.findByGroupIdIn(Set.of(adminGroupId))).thenReturn(List.of(
                UserAccessGroup.builder().userId(userId).groupId(adminGroupId).build()
        ));

        assertThatThrownBy(() -> service.updateUserGroups(
                ctx, userId, new AccessDtos.UpdateUserGroupsRequest(List.of()), new MockHttpServletRequest()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Anti-lockout");
    }

    @Test
    void crossOrgUserIdorIsRejectedOnEffectiveAccessAndUpdateUserGroups() {
        UUID orgA = UUID.randomUUID();
        UUID foreignUser = UUID.randomUUID();
        UUID orgAGroup = UUID.randomUUID();
        OrgContext ctx = new OrgContext(UUID.randomUUID(), "admin", orgA, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        when(userRepo.findById(foreignUser)).thenReturn(Optional.of(
                User.builder().id(foreignUser).username("foreign").status("ACTIVE").build()
        ));
        when(accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgA)).thenReturn(List.of(
                AccessGroup.builder().id(orgAGroup).orgId(orgA).slug("org-a-group").isActive(true).build()
        ));
        when(userAccessGroupRepo.findByUserId(foreignUser)).thenReturn(List.of()); // Not in org A

        assertThatThrownBy(() -> service.getEffectiveAccess(ctx, foreignUser))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not found in active organization");

        assertThatThrownBy(() -> service.updateUserGroups(
                ctx, foreignUser, new AccessDtos.UpdateUserGroupsRequest(List.of(orgAGroup)), new MockHttpServletRequest()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not found in active organization");
    }

    @Test
    void antiLockoutPreventsDeactivatingLastOrgAdminGroup() {
        UUID orgId = UUID.randomUUID();
        UUID adminGroupId = UUID.randomUUID();
        UUID accessAppId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(UUID.randomUUID(), "admin", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        when(accessGroupRepo.findById(adminGroupId)).thenReturn(Optional.of(
                AccessGroup.builder().id(adminGroupId).orgId(orgId).slug("org-admins").isActive(true).build()
        ));
        when(subAppRepo.findByCodeIgnoreCase("access")).thenReturn(Optional.of(
                SubAppEntity.builder().id(accessAppId).code("access").build()
        ));
        when(groupAppAccessRepo.findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessAppId)).thenReturn(List.of(
                GroupAppAccess.builder().groupId(adminGroupId).orgId(orgId).subAppId(accessAppId)
                        .baseTier("ORG_ADMIN").isActive(true).build()
        ));

        assertThatThrownBy(() -> service.updateGroup(
                ctx, adminGroupId,
                new AccessDtos.GroupRequest("org-admins", "Org Admins", null, "LOCAL", null, false),
                new MockHttpServletRequest()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Anti-lockout");
    }

    @Test
    void updateGroupMembersEnforcesAntiLockoutOnLastAdminRemoval() {
        UUID orgId = UUID.randomUUID();
        UUID adminGroupId = UUID.randomUUID();
        UUID adminUserId = UUID.randomUUID();
        UUID accessAppId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(adminUserId, "admin", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        AccessGroup adminGroup = AccessGroup.builder().id(adminGroupId).orgId(orgId).slug("org-admins").isActive(true).build();
        when(accessGroupRepo.findById(adminGroupId)).thenReturn(Optional.of(adminGroup));
        when(userAccessGroupRepo.findByGroupId(adminGroupId)).thenReturn(List.of(
                UserAccessGroup.builder().userId(adminUserId).groupId(adminGroupId).build()
        ));
        when(subAppRepo.findByCodeIgnoreCase("access")).thenReturn(Optional.of(
                SubAppEntity.builder().id(accessAppId).code("access").build()
        ));
        when(groupAppAccessRepo.findByOrgIdAndSubAppIdAndIsActiveTrue(orgId, accessAppId)).thenReturn(List.of(
                GroupAppAccess.builder().groupId(adminGroupId).orgId(orgId).subAppId(accessAppId)
                        .baseTier("ORG_ADMIN").isActive(true).build()
        ));

        assertThatThrownBy(() -> service.updateGroupMembers(
                ctx, adminGroupId, new AccessDtos.UpdateGroupMembersRequest(List.of()), new MockHttpServletRequest()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Anti-lockout");
    }

    @Test
    void createStarterGroupsCreatesMissingStaffAndViewersOnly() {
        UUID orgId = UUID.randomUUID();
        UUID accessAppId = UUID.randomUUID();
        UUID trackerAppId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(UUID.randomUUID(), "admin", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        when(orgRepo.findById(orgId)).thenReturn(Optional.of(
                com.kuleanasystems.auth.entity.Organization.builder()
                        .id(orgId).slug("tmk").name("Takai Mine Karate").status("ACTIVE").build()
        ));
        when(orgSubAppRepo.findByOrgIdAndIsEnabledTrue(orgId)).thenReturn(List.of(
                com.kuleanasystems.auth.entity.OrgSubApp.builder().orgId(orgId).subAppId(accessAppId).isEnabled(true).build(),
                com.kuleanasystems.auth.entity.OrgSubApp.builder().orgId(orgId).subAppId(trackerAppId).isEnabled(true).build()
        ));
        when(subAppRepo.findByIsReleasedTrueOrderByDisplayOrderAsc()).thenReturn(List.of(
                SubAppEntity.builder().id(accessAppId).code("access").displayName("Access Control").basePath("/access").isReleased(true).displayOrder(1).build(),
                SubAppEntity.builder().id(trackerAppId).code("tracker").displayName("Tracker").basePath("/tracker").isReleased(true).displayOrder(2).build()
        ));
        // org-admins already exists; staff & viewers missing
        when(accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "org-admins")).thenReturn(Optional.of(
                AccessGroup.builder().id(UUID.randomUUID()).orgId(orgId).slug("org-admins").isActive(true).build()
        ));
        when(accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "staff")).thenReturn(Optional.empty());
        when(accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "viewers")).thenReturn(Optional.empty());
        when(accessGroupRepo.save(org.mockito.ArgumentMatchers.any(AccessGroup.class))).thenAnswer(inv -> {
            AccessGroup g = inv.getArgument(0);
            g.setId(UUID.randomUUID());
            return g;
        });
        when(accessGroupRepo.findByOrgIdOrderByDisplayNameAsc(orgId)).thenReturn(List.of());

        service.createStarterGroups(ctx, new MockHttpServletRequest());

        // Only 2 groups created (staff + viewers)
        org.mockito.Mockito.verify(accessGroupRepo, org.mockito.Mockito.times(2)).save(org.mockito.ArgumentMatchers.any(AccessGroup.class));
        // Only 2 business-app grants created (staff->tracker OPERATOR, viewers->tracker VIEWER)
        org.mockito.Mockito.verify(groupAppAccessRepo, org.mockito.Mockito.times(2)).save(org.mockito.ArgumentMatchers.any(GroupAppAccess.class));
    }

    @Test
    void createUserEmitsBothUserCreatedAndUserAccessProvisioned() {
        UUID orgId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(adminId, "admin", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of());

        when(userRepo.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
        when(userRepo.save(org.mockito.ArgumentMatchers.any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
        when(accessGroupRepo.findById(groupId)).thenReturn(Optional.of(
                AccessGroup.builder().id(groupId).orgId(orgId).slug("staff").displayName("Staff").idpProvider("LOCAL").isActive(true).build()
        ));

        AccessDtos.OrgUserResponse resp = service.createUser(
                ctx,
                new AccessDtos.CreateUserRequest("newuser", "StrongPass1!", "New", "User", "New User", List.of(groupId)),
                new MockHttpServletRequest()
        );

        org.mockito.Mockito.verify(trackerEmitter).emitUserCreated(
                org.mockito.ArgumentMatchers.eq(orgId),
                org.mockito.ArgumentMatchers.eq(resp.id()),
                org.mockito.ArgumentMatchers.eq(adminId),
                org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.eq(List.of(groupId)),
                org.mockito.ArgumentMatchers.eq("ADMIN_CREATE")
        );
        org.mockito.Mockito.verify(trackerEmitter).emitUserAccessProvisioned(
                org.mockito.ArgumentMatchers.eq(orgId),
                org.mockito.ArgumentMatchers.eq(resp.id()),
                org.mockito.ArgumentMatchers.eq(adminId),
                org.mockito.ArgumentMatchers.eq(List.of(groupId)),
                org.mockito.ArgumentMatchers.eq("ADMIN_CREATE")
        );
    }
}
