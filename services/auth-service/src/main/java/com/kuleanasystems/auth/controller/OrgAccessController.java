package com.kuleanasystems.auth.controller;

import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.service.OrgAccessService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Org Admin Access Control Panel API ({@code /api/access/org/*}).
 */
@RestController
@RequestMapping("/api/access/org")
@RequiresAccess(app = SubApp.ACCESS, minTier = AccessTier.ORG_ADMIN)
@RequiredArgsConstructor
public class OrgAccessController {

    private final OrgAccessService orgAccessService;

    @GetMapping("/overview")
    public AccessDtos.OverviewResponse overview() {
        return orgAccessService.getOverview(OrgContextHolder.require());
    }

    @GetMapping("/users")
    public List<AccessDtos.OrgUserResponse> listUsers() {
        return orgAccessService.listUsers(OrgContextHolder.require());
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public AccessDtos.OrgUserResponse createUser(
            @Valid @RequestBody AccessDtos.CreateUserRequest request,
            HttpServletRequest httpReq
    ) {
        return orgAccessService.createUser(OrgContextHolder.require(), request, httpReq);
    }

    @GetMapping("/users/{userId}/effective-access")
    public AccessDtos.EffectiveAccessResponse effectiveAccess(@PathVariable UUID userId) {
        return orgAccessService.getEffectiveAccess(OrgContextHolder.require(), userId);
    }

    @PutMapping("/users/{userId}/groups")
    public ResponseEntity<Void> updateUserGroups(
            @PathVariable UUID userId,
            @Valid @RequestBody AccessDtos.UpdateUserGroupsRequest request,
            HttpServletRequest httpReq
    ) {
        orgAccessService.updateUserGroups(OrgContextHolder.require(), userId, request, httpReq);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/groups")
    public List<AccessDtos.GroupResponse> listGroups() {
        return orgAccessService.listGroups(OrgContextHolder.require());
    }

    @PostMapping("/groups/starter")
    public List<AccessDtos.GroupResponse> createStarterGroups(HttpServletRequest httpReq) {
        return orgAccessService.createStarterGroups(OrgContextHolder.require(), httpReq);
    }

    @PutMapping("/groups/{groupId}/members")
    public ResponseEntity<Void> updateGroupMembers(
            @PathVariable UUID groupId,
            @Valid @RequestBody AccessDtos.UpdateGroupMembersRequest request,
            HttpServletRequest httpReq
    ) {
        orgAccessService.updateGroupMembers(OrgContextHolder.require(), groupId, request, httpReq);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    public AccessDtos.GroupResponse createGroup(
            @Valid @RequestBody AccessDtos.GroupRequest request,
            HttpServletRequest httpReq
    ) {
        return orgAccessService.createGroup(OrgContextHolder.require(), request, httpReq);
    }

    @PutMapping("/groups/{groupId}")
    public AccessDtos.GroupResponse updateGroup(
            @PathVariable UUID groupId,
            @Valid @RequestBody AccessDtos.GroupRequest request,
            HttpServletRequest httpReq
    ) {
        return orgAccessService.updateGroup(OrgContextHolder.require(), groupId, request, httpReq);
    }

    @DeleteMapping("/groups/{groupId}")
    public ResponseEntity<Void> deleteGroup(@PathVariable UUID groupId, HttpServletRequest httpReq) {
        orgAccessService.deleteGroup(OrgContextHolder.require(), groupId, httpReq);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/groups/app-matrix")
    public AccessDtos.AppMatrixResponse appMatrix() {
        return orgAccessService.getAppMatrix(OrgContextHolder.require());
    }

    @PutMapping("/groups/{groupId}/apps")
    public ResponseEntity<Void> updateGroupApps(
            @PathVariable UUID groupId,
            @Valid @RequestBody AccessDtos.UpdateGroupAppsRequest request,
            HttpServletRequest httpReq
    ) {
        orgAccessService.updateGroupApps(OrgContextHolder.require(), groupId, request, httpReq);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/groups/{groupId}/assets")
    public List<AccessDtos.AssetPermissionEntry> getGroupAssets(
            @PathVariable UUID groupId,
            @RequestParam("app") String appCode
    ) {
        return orgAccessService.getGroupAssets(OrgContextHolder.require(), groupId, appCode);
    }

    @PutMapping("/groups/{groupId}/assets")
    public ResponseEntity<Void> updateGroupAssets(
            @PathVariable UUID groupId,
            @Valid @RequestBody AccessDtos.UpdateGroupAssetsRequest request,
            HttpServletRequest httpReq
    ) {
        orgAccessService.updateGroupAssets(OrgContextHolder.require(), groupId, request, httpReq);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/audit")
    public List<AccessDtos.AuditLogResponse> auditLog(
            @RequestParam(name = "limit", defaultValue = "100") int limit
    ) {
        return orgAccessService.getAuditLog(OrgContextHolder.require(), limit);
    }
}
