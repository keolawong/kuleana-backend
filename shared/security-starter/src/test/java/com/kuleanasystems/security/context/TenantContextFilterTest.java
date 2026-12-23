package com.kuleanasystems.security.context;

import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantContextFilterTest {

    private final TenantContextFilter filter = new TenantContextFilter();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        OrgContextHolder.clear();
    }

    private void setAuth(OrgContext ctx) {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                ctx.username(), null, List.of()
        );
        auth.setDetails(ctx);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void matchingOrgHeaderPopulatesAndClearsContext() throws Exception {
        UUID orgId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(
                UUID.randomUUID(), "alice", orgId, false, false,
                Set.of(PlatformRole.APP_USER), Map.of(SubApp.TRACKER, AccessTier.OPERATOR), List.of()
        );
        setAuth(ctx);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/tracker/items");
        req.addHeader(TenantContextFilter.HEADER_ORG_ID, orgId.toString());
        MockHttpServletResponse resp = new MockHttpServletResponse();

        OrgContext[] observed = new OrgContext[1];
        FilterChain chain = (r, s) -> observed[0] = OrgContextHolder.get();

        filter.doFilter(req, resp, chain);

        assertThat(resp.getStatus()).isEqualTo(200);
        assertThat(observed[0]).isNotNull();
        assertThat(observed[0].activeOrgId()).isEqualTo(orgId);
        assertThat(OrgContextHolder.get()).isNull(); // cleared in finally
    }

    @Test
    void mismatchedOrgHeaderReturns403AndDoesNotInvokeChain() throws Exception {
        UUID tokenOrg = UUID.randomUUID();
        UUID headerOrg = UUID.randomUUID();
        OrgContext ctx = new OrgContext(
                UUID.randomUUID(), "alice", tokenOrg, false, false,
                Set.of(PlatformRole.APP_USER), Map.of(SubApp.TRACKER, AccessTier.OPERATOR), List.of()
        );
        setAuth(ctx);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/tracker/items");
        req.addHeader(TenantContextFilter.HEADER_ORG_ID, headerOrg.toString());
        MockHttpServletResponse resp = new MockHttpServletResponse();

        boolean[] called = {false};
        filter.doFilter(req, resp, (r, s) -> called[0] = true);

        assertThat(called[0]).isFalse();
        assertThat(resp.getStatus()).isEqualTo(403);
        assertThat(resp.getContentAsString()).contains("does not match token activeOrg");
        assertThat(OrgContextHolder.get()).isNull();
    }

    @Test
    void malformedOrgHeaderReturns400() throws Exception {
        OrgContext ctx = new OrgContext(
                UUID.randomUUID(), "alice", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.APP_USER), Map.of(), List.of()
        );
        setAuth(ctx);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/tracker/items");
        req.addHeader(TenantContextFilter.HEADER_ORG_ID, "not-a-uuid");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        filter.doFilter(req, resp, (r, s) -> {});

        assertThat(resp.getStatus()).isEqualTo(400);
    }

    @Test
    void orgScopeAllRejectedForNonSuperAdmin() throws Exception {
        OrgContext ctx = new OrgContext(
                UUID.randomUUID(), "alice", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of()
        );
        setAuth(ctx);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/platform/orgs");
        req.addHeader(TenantContextFilter.HEADER_ORG_ID, "all");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        boolean[] called = {false};
        filter.doFilter(req, resp, (r, s) -> called[0] = true);

        assertThat(called[0]).isFalse();
        assertThat(resp.getStatus()).isEqualTo(403);
    }

    @Test
    void orgScopeAllAllowedForSuperAdminAndMarksPlatformScope() throws Exception {
        OrgContext ctx = new OrgContext(
                UUID.randomUUID(), "super", UUID.randomUUID(), false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(), List.of()
        );
        setAuth(ctx);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/platform/orgs");
        req.addHeader(TenantContextFilter.HEADER_ORG_SCOPE, "all");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        OrgContext[] observed = new OrgContext[1];
        filter.doFilter(req, resp, (r, s) -> observed[0] = OrgContextHolder.get());

        assertThat(resp.getStatus()).isEqualTo(200);
        assertThat(TenantContextFilter.isPlatformScopeRequested(req)).isTrue();
        assertThat(observed[0].superAdmin()).isTrue();
        assertThat(observed[0].activeOrgId()).isNull();
        assertThat(OrgContextHolder.get()).isNull();
    }

    @Test
    void contextIsClearedEvenWhenDownstreamThrows() {
        UUID orgId = UUID.randomUUID();
        OrgContext ctx = new OrgContext(
                UUID.randomUUID(), "alice", orgId, false, false,
                Set.of(PlatformRole.APP_USER), Map.of(), List.of()
        );
        setAuth(ctx);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/tracker/boom");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(req, resp, (r, s) -> {
            assertThat(OrgContextHolder.get()).isNotNull();
            throw new RuntimeException("boom");
        })).isInstanceOf(RuntimeException.class);

        assertThat(OrgContextHolder.get()).isNull();
    }
}
