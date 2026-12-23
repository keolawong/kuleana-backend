package com.kuleanasystems.auth.controller;

import com.kuleanasystems.auth.dto.AccessDtos;
import com.kuleanasystems.auth.service.SuperAccessService;
import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Kule Super Admin platform-scoped Access Control API ({@code /api/access/super/*}).
 */
@RestController
@RequestMapping("/api/access/super")
@PlatformScope(allowedRoles = {PlatformRole.KULE_SUPER_ADMIN})
@RequiredArgsConstructor
public class SuperAccessController {

    private final SuperAccessService superAccessService;

    @GetMapping("/organizations")
    public List<AccessDtos.OrganizationDetailResponse> listOrganizations() {
        return superAccessService.listOrganizations();
    }

    @PostMapping("/organizations")
    @ResponseStatus(HttpStatus.CREATED)
    public AccessDtos.OrganizationDetailResponse createOrganization(
            @Valid @RequestBody AccessDtos.OrganizationRequest request,
            HttpServletRequest httpReq
    ) {
        return superAccessService.createOrganization(OrgContextHolder.require(), request, httpReq);
    }

    @PutMapping("/organizations/{orgId}")
    public AccessDtos.OrganizationDetailResponse updateOrganization(
            @PathVariable UUID orgId,
            @Valid @RequestBody AccessDtos.OrganizationRequest request,
            HttpServletRequest httpReq
    ) {
        return superAccessService.updateOrganization(OrgContextHolder.require(), orgId, request, httpReq);
    }

    @PutMapping("/organizations/{orgId}/apps")
    public ResponseEntity<Void> updateOrganizationApps(
            @PathVariable UUID orgId,
            @Valid @RequestBody AccessDtos.UpdateOrgAppsRequest request,
            HttpServletRequest httpReq
    ) {
        superAccessService.updateOrganizationApps(OrgContextHolder.require(), orgId, request, httpReq);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sub-apps")
    public List<AccessDtos.SubAppResponse> listSubApps() {
        return superAccessService.listSubApps();
    }

    @PutMapping("/sub-apps/{code}")
    public AccessDtos.SubAppResponse updateSubApp(
            @PathVariable String code,
            @Valid @RequestBody AccessDtos.UpdateSubAppRequest request,
            HttpServletRequest httpReq
    ) {
        return superAccessService.updateSubApp(OrgContextHolder.require(), code, request, httpReq);
    }

    @GetMapping("/platform-admins")
    public List<AccessDtos.PlatformAdminResponse> listPlatformAdmins() {
        return superAccessService.listPlatformAdmins();
    }

    @PostMapping("/platform-admins")
    @ResponseStatus(HttpStatus.CREATED)
    public AccessDtos.PlatformAdminResponse createPlatformAdmin(
            @Valid @RequestBody AccessDtos.PlatformAdminRequest request,
            HttpServletRequest httpReq
    ) {
        return superAccessService.createPlatformAdmin(OrgContextHolder.require(), request, httpReq);
    }

    @DeleteMapping("/platform-admins/{id}")
    public ResponseEntity<Void> deletePlatformAdmin(@PathVariable UUID id, HttpServletRequest httpReq) {
        superAccessService.deletePlatformAdmin(OrgContextHolder.require(), id, httpReq);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/global-groups")
    public List<AccessDtos.GroupResponse> listGlobalGroups() {
        return superAccessService.listGlobalGroups();
    }

    @PostMapping("/global-groups")
    @ResponseStatus(HttpStatus.CREATED)
    public AccessDtos.GroupResponse createGlobalGroup(
            @Valid @RequestBody AccessDtos.GroupRequest request,
            HttpServletRequest httpReq
    ) {
        return superAccessService.createGlobalGroup(OrgContextHolder.require(), request, httpReq);
    }

    @PutMapping("/global-groups/{groupId}")
    public AccessDtos.GroupResponse updateGlobalGroup(
            @PathVariable UUID groupId,
            @Valid @RequestBody AccessDtos.GroupRequest request,
            HttpServletRequest httpReq
    ) {
        return superAccessService.updateGlobalGroup(OrgContextHolder.require(), groupId, request, httpReq);
    }

    @GetMapping("/audit")
    public List<AccessDtos.AuditLogResponse> auditLog(
            @RequestParam(name = "limit", defaultValue = "100") int limit
    ) {
        return superAccessService.getGlobalAuditLog(limit);
    }
}
