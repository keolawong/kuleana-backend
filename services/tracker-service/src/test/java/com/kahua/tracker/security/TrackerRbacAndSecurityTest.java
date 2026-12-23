package com.kahua.tracker.security;

import com.kuleanasystems.security.InternalServiceAuthFilter;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrackerRbacAndSecurityTest {

    private final TrackerAccessService accessService = new TrackerAccessService();

    @AfterEach
    void cleanup() {
        OrgContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void canonicalRoleMapping_handlesLegacyVariants() {
        assertEquals(TrackerRole.VIEWER, TrackerRole.fromAuthority("ROLE_asset-read"));
        assertEquals(TrackerRole.OPERATOR, TrackerRole.fromAuthority("editor"));
        assertEquals(TrackerRole.CONTROL_APPROVER, TrackerRole.fromAuthority("ROLE_CONTROL_APPROVER"));
        assertEquals(TrackerRole.AUDITOR, TrackerRole.fromAuthority("auditor"));
        assertEquals(TrackerRole.ADMIN, TrackerRole.fromAuthority("ROLE_SUPERADMIN"));
        assertNull(TrackerRole.fromAuthority("UNKNOWN_ROLE"));
    }

    @Test
    void auditorRole_cannotCombineWithOperatorOrApprover_sodEnforced() {
        UUID orgId = UUID.randomUUID();
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "alice", orgId, false, false,
                Set.of(), Map.of(SubApp.TRACKER, AccessTier.AUDITOR), List.of()
        ));
        Authentication conflictAuth = new UsernamePasswordAuthenticationToken(
                "alice", null,
                List.of(
                        new SimpleGrantedAuthority("ROLE_AUDITOR"),
                        new SimpleGrantedAuthority("ROLE_OPERATOR")
                ));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> accessService.requirePermission(conflictAuth, TrackerPermission.AUDIT_READ));
        assertEquals(403, ex.getStatusCode().value());

        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "mallory", orgId, false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(SubApp.TRACKER, AccessTier.AUDITOR), List.of()
        ));
        Authentication adminAuditorConflict = new UsernamePasswordAuthenticationToken(
                "mallory", null,
                List.of(
                        new SimpleGrantedAuthority(PlatformRole.KULE_SUPER_ADMIN.asAuthority()),
                        new SimpleGrantedAuthority("ROLE_AUDITOR")
                ));
        ResponseStatusException adminEx = assertThrows(ResponseStatusException.class,
                () -> accessService.requirePermission(adminAuditorConflict, TrackerPermission.AUDIT_READ));
        assertEquals(403, adminEx.getStatusCode().value());

        // SuperAdmin without explicit APPROVER tier gets read-only audit, never APPROVAL_DECIDE (SoD)
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "sa", orgId, false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(), List.of()
        ));
        Authentication superAdminOnly = new UsernamePasswordAuthenticationToken(
                "sa", null,
                List.of(new SimpleGrantedAuthority(PlatformRole.KULE_SUPER_ADMIN.asAuthority())));
        assertFalse(accessService.hasPermission(superAdminOnly, TrackerPermission.APPROVAL_DECIDE));
        assertTrue(accessService.hasPermission(superAdminOnly, TrackerPermission.AUDIT_READ));
    }

    @Test
    void orgContextTiersAndAssetGrants_drivePermissionsAndOrgId() {
        UUID orgId = UUID.randomUUID();
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "bob", orgId, false, false,
                Set.of(PlatformRole.APP_USER),
                Map.of(SubApp.TRACKER, AccessTier.VIEWER),
                List.of(new AssetGrant("tracker", "approval", null, AccessLevel.APPROVE))
        ));

        assertEquals(orgId, accessService.requireOrgId());
        assertTrue(accessService.hasPermission(null, TrackerPermission.PROCESS_READ));
        assertFalse(accessService.hasPermission(null, TrackerPermission.PROCESS_WRITE));
        assertTrue(accessService.hasPermission(null, TrackerPermission.APPROVAL_DECIDE));
    }

    @Test
    void requireOrgId_throwsWhenContextOrOrgMissing() {
        ResponseStatusException unauth = assertThrows(ResponseStatusException.class, accessService::requireOrgId);
        assertEquals(401, unauth.getStatusCode().value());

        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "sa", null, false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(), List.of()
        ));
        ResponseStatusException badReq = assertThrows(ResponseStatusException.class, accessService::requireOrgId);
        assertEquals(400, badReq.getStatusCode().value());
    }

    @Test
    void internalServiceAuthFilter_grantsRoleServiceForValidKey() throws Exception {
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter("super-secret-internal-key");
        FilterChain chain = mock(FilterChain.class);

        MockHttpServletRequest badReq = new MockHttpServletRequest("POST", "/api/internal/tasks/process-batch/123");
        badReq.addHeader(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "wrong-key");
        MockHttpServletResponse badRes = new MockHttpServletResponse();
        filter.doFilter(badReq, badRes, chain);
        assertNull(SecurityContextHolder.getContext().getAuthentication());

        MockHttpServletRequest goodReq = new MockHttpServletRequest("POST", "/api/internal/tasks/process-batch/123");
        goodReq.addHeader(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "super-secret-internal-key");
        MockHttpServletResponse goodRes = new MockHttpServletResponse();
        filter.doFilter(goodReq, goodRes, chain);
        assertNotNull(SecurityContextHolder.getContext().getAuthentication(), "Authentication must be set");
        List<String> authorities = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .map(a -> a.getAuthority()).toList();
        assertTrue(authorities.contains(PlatformRole.SERVICE.asAuthority()),
                "Expected ROLE_SERVICE but got: " + authorities);
    }
}
