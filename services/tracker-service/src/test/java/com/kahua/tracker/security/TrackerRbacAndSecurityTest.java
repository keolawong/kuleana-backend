package com.kahua.tracker.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrackerRbacAndSecurityTest {

    private final TrackerAccessService accessService = new TrackerAccessService();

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
        Authentication conflictAuth = new UsernamePasswordAuthenticationToken(
                "alice", null,
                List.of(
                        new SimpleGrantedAuthority("ROLE_AUDITOR"),
                        new SimpleGrantedAuthority("ROLE_OPERATOR"),
                        new SimpleGrantedAuthority("ORG_" + orgId)
                ));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> accessService.requirePermission(conflictAuth, TrackerPermission.AUDIT_READ));
        assertEquals(403, ex.getStatusCode().value());

        Authentication adminAuditorConflict = new UsernamePasswordAuthenticationToken(
                "mallory", null,
                List.of(
                        new SimpleGrantedAuthority("ROLE_SUPERADMIN"),
                        new SimpleGrantedAuthority("ROLE_AUDITOR"),
                        new SimpleGrantedAuthority("ORG_" + orgId)
                ));
        ResponseStatusException adminEx = assertThrows(ResponseStatusException.class,
                () -> accessService.requirePermission(adminAuditorConflict, TrackerPermission.AUDIT_READ));
        assertEquals(403, adminEx.getStatusCode().value());

        Authentication superAdminOnly = new UsernamePasswordAuthenticationToken(
                "sa", null,
                List.of(
                        new SimpleGrantedAuthority("ROLE_SUPERADMIN"),
                        new SimpleGrantedAuthority("ORG_" + orgId)
                ));
        assertFalse(accessService.hasPermission(superAdminOnly, TrackerPermission.APPROVAL_DECIDE));
        assertTrue(accessService.hasPermission(superAdminOnly, TrackerPermission.AUDIT_READ));
    }

    @Test
    void requireOrgId_rejectsCrossTenantRequest() {
        UUID userOrg = UUID.randomUUID();
        UUID otherOrg = UUID.randomUUID();
        Authentication auth = new UsernamePasswordAuthenticationToken(
                "bob", null,
                List.of(
                        new SimpleGrantedAuthority("ROLE_VIEWER"),
                        new SimpleGrantedAuthority("ORG_" + userOrg)
                ));

        assertEquals(userOrg, accessService.requireOrgId(userOrg.toString(), auth));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> accessService.requireOrgId(otherOrg.toString(), auth));
        assertEquals(403, ex.getStatusCode().value());
    }

    @Test
    void internalTaskFilter_rejectsInvalidKey_andAllowsValidKey() throws Exception {
        InternalTaskApiKeyFilter filter = new InternalTaskApiKeyFilter("super-secret-internal-key");
        FilterChain chain = mock(FilterChain.class);

        try {
            MockHttpServletRequest badReq = new MockHttpServletRequest("POST", "/api/internal/tasks/process-batch/123");
            badReq.addHeader("X-Internal-Task-Key", "wrong-key");
            MockHttpServletResponse badRes = new MockHttpServletResponse();
            filter.doFilterInternal(badReq, badRes, chain);
            assertEquals(401, badRes.getStatus());
            verifyNoInteractions(chain);

            MockHttpServletRequest goodReq = new MockHttpServletRequest("POST", "/api/internal/tasks/process-batch/123");
            goodReq.addHeader("X-Internal-Task-Key", "super-secret-internal-key");
            MockHttpServletResponse goodRes = new MockHttpServletResponse();
            filter.doFilterInternal(goodReq, goodRes, chain);
            assertEquals(200, goodRes.getStatus());
            verify(chain).doFilter(goodReq, goodRes);
            assertNotNull(SecurityContextHolder.getContext().getAuthentication(), "Authentication must be set");
            List<String> authorities = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                    .map(a -> a.getAuthority()).toList();
            assertTrue(authorities.contains(InternalTaskApiKeyFilter.INTERNAL_TASK_AUTHORITY),
                    "Expected ROLE_INTERNAL_TASK but got: " + authorities);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
