package com.kuleanasystems.security.authz;

import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.annotation.PublicEndpoint;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.context.TenantContextFilter;
import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessEvaluatorAndSodTest {

    private final SegregationOfDutiesPolicy sodPolicy = new SegregationOfDutiesPolicy();
    private final AccessEvaluator evaluator = new AccessEvaluator(sodPolicy);
    private final AccessAuthorizationInterceptor interceptor = new AccessAuthorizationInterceptor(evaluator);

    @AfterEach
    void tearDown() {
        OrgContextHolder.clear();
    }

    @Test
    void accessTierSatisfiesEnforcesAuditorSeparation() {
        // AUDITOR satisfies VIEWER and AUDITOR only
        assertThat(AccessTier.AUDITOR.satisfies(AccessTier.VIEWER)).isTrue();
        assertThat(AccessTier.AUDITOR.satisfies(AccessTier.AUDITOR)).isTrue();
        assertThat(AccessTier.AUDITOR.satisfies(AccessTier.OPERATOR)).isFalse();
        assertThat(AccessTier.AUDITOR.satisfies(AccessTier.MANAGER)).isFalse();
        assertThat(AccessTier.AUDITOR.satisfies(AccessTier.APPROVER)).isFalse();
        assertThat(AccessTier.AUDITOR.satisfies(AccessTier.ORG_ADMIN)).isFalse();

        // Operational hierarchy
        assertThat(AccessTier.OPERATOR.satisfies(AccessTier.VIEWER)).isTrue();
        assertThat(AccessTier.MANAGER.satisfies(AccessTier.OPERATOR)).isTrue();
        assertThat(AccessTier.APPROVER.satisfies(AccessTier.MANAGER)).isTrue();
        assertThat(AccessTier.ORG_ADMIN.satisfies(AccessTier.APPROVER)).isTrue();
        assertThat(AccessTier.VIEWER.satisfies(AccessTier.OPERATOR)).isFalse();
        assertThat(AccessTier.OPERATOR.satisfies(AccessTier.AUDITOR)).isFalse();
    }

    @Test
    void accessLevelSatisfiesFollowsRankOrder() {
        assertThat(AccessLevel.ADMIN.satisfies(AccessLevel.APPROVE)).isTrue();
        assertThat(AccessLevel.APPROVE.satisfies(AccessLevel.MANAGE)).isTrue();
        assertThat(AccessLevel.MANAGE.satisfies(AccessLevel.WRITE)).isTrue();
        assertThat(AccessLevel.WRITE.satisfies(AccessLevel.READ)).isTrue();
        assertThat(AccessLevel.READ.satisfies(AccessLevel.WRITE)).isFalse();
        assertThat(AccessLevel.NONE.satisfies(AccessLevel.READ)).isFalse();
    }

    @Test
    void segregationOfDutiesRejectsAuditorCombinedWithOperatorOrApprover() {
        assertThat(sodPolicy.hasConflict(List.of(AccessTier.AUDITOR, AccessTier.OPERATOR))).isTrue();
        assertThat(sodPolicy.hasConflict(List.of(AccessTier.AUDITOR, AccessTier.APPROVER))).isTrue();
        assertThat(sodPolicy.hasConflict(List.of(AccessTier.AUDITOR, AccessTier.MANAGER))).isTrue();

        assertThat(sodPolicy.canAssignTier(List.of(AccessTier.AUDITOR), AccessTier.OPERATOR)).isFalse();
        assertThat(sodPolicy.canAssignTier(List.of(AccessTier.APPROVER), AccessTier.AUDITOR)).isFalse();

        assertThatThrownBy(() -> sodPolicy.validateNoConflict(
                List.of(AccessTier.AUDITOR, AccessTier.APPROVER), "org-1/tracker"))
                .isInstanceOf(SegregationOfDutiesException.class)
                .hasMessageContaining("AUDITOR");

        // Allowed combinations
        assertThat(sodPolicy.hasConflict(List.of(AccessTier.AUDITOR, AccessTier.VIEWER))).isFalse();
        assertThat(sodPolicy.hasConflict(List.of(AccessTier.OPERATOR, AccessTier.APPROVER))).isFalse();
        assertThat(sodPolicy.canAssignTier(List.of(AccessTier.OPERATOR), AccessTier.MANAGER)).isTrue();
    }

    @Test
    void accessEvaluatorChecksAppTiersAssetGrantsAndPlatformScope() {
        UUID projectA = UUID.randomUUID();
        UUID projectB = UUID.randomUUID();
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "alice", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.APP_USER),
                Map.of(SubApp.TRACKER, AccessTier.OPERATOR),
                List.of(
                        new AssetGrant("tracker", "project", projectA, AccessLevel.APPROVE),
                        new AssetGrant("assets", "warehouse", null, AccessLevel.READ) // wildcard
                )
        ));

        assertThat(evaluator.hasAppAccess(SubApp.TRACKER, AccessTier.OPERATOR)).isTrue();
        assertThat(evaluator.hasAppAccess(SubApp.TRACKER, AccessTier.MANAGER)).isFalse();
        assertThat(evaluator.hasAppAccess("tracker", "VIEWER")).isTrue();
        assertThat(evaluator.hasAppAccess(SubApp.ASSETS, AccessTier.VIEWER)).isFalse();

        assertThat(evaluator.hasAssetAccess(SubApp.TRACKER, "project", projectA, AccessLevel.APPROVE)).isTrue();
        assertThat(evaluator.hasAssetAccess(SubApp.TRACKER, "project", projectB, AccessLevel.READ)).isFalse();
        assertThat(evaluator.hasAssetAccess(SubApp.ASSETS, "warehouse", UUID.randomUUID(), AccessLevel.READ)).isTrue();
        assertThat(evaluator.hasAssetAccess(SubApp.ASSETS, "warehouse", UUID.randomUUID(), AccessLevel.WRITE)).isFalse();

        assertThat(evaluator.isSuperAdmin()).isFalse();
        assertThat(evaluator.isOrgAdmin()).isFalse();
        assertThat(evaluator.hasPlatformScope(PlatformRole.KULE_SUPER_ADMIN)).isFalse();
    }

    @Test
    void interceptorEnforcesAnnotationsAndPlatformScopeHeader() throws Exception {
        TestController controller = new TestController();
        HandlerMethod publicMethod = handler(controller, "publicOp");
        HandlerMethod trackerOp = handler(controller, "trackerOp");
        HandlerMethod platformOp = handler(controller, "platformOp");

        // @PublicEndpoint always allowed even with no OrgContext
        MockHttpServletResponse r1 = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), r1, publicMethod)).isTrue();

        // Operator allowed on trackerOp, denied on platformOp
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "op", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.APP_USER), Map.of(SubApp.TRACKER, AccessTier.OPERATOR), List.of()
        ));
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), trackerOp)).isTrue();

        MockHttpServletResponse r2 = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), r2, platformOp)).isFalse();
        assertThat(r2.getStatus()).isEqualTo(403);

        // Super Admin with X-Org-Scope: all allowed on @PlatformScope, denied on org-scoped trackerOp
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "super", null, false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(), List.of()
        ));
        MockHttpServletRequest allReq = new MockHttpServletRequest();
        allReq.setAttribute(TenantContextFilter.PLATFORM_SCOPE_ATTR, Boolean.TRUE);
        assertThat(interceptor.preHandle(allReq, new MockHttpServletResponse(), platformOp)).isTrue();

        MockHttpServletResponse r3 = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(allReq, r3, trackerOp)).isFalse();
        assertThat(r3.getStatus()).isEqualTo(403);

        // M4: Deny-by-default on unannotated controller method
        HandlerMethod unannotated = handler(controller, "unannotatedOp");
        MockHttpServletResponse r4 = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), r4, unannotated)).isFalse();
        assertThat(r4.getStatus()).isEqualTo(403);

        // M4: Class-level @PublicEndpoint must NOT bypass method-level @PlatformScope
        PublicClassWithProtectedMethod mixed = new PublicClassWithProtectedMethod();
        OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "op", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.APP_USER), Map.of(), List.of()
        ));
        MockHttpServletResponse r5 = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(new MockHttpServletRequest(), r5, handler(mixed, "adminOnly"))).isFalse();
        assertThat(r5.getStatus()).isEqualTo(403);
    }

    private static HandlerMethod handler(Object controller, String methodName) throws Exception {
        Method m = controller.getClass().getDeclaredMethod(methodName);
        return new HandlerMethod(controller, m);
    }

    static class TestController {
        @PublicEndpoint
        void publicOp() {}

        @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.OPERATOR)
        void trackerOp() {}

        @PlatformScope(allowedRoles = {PlatformRole.KULE_SUPER_ADMIN, PlatformRole.PLATFORM_AUDITOR})
        void platformOp() {}

        void unannotatedOp() {}
    }

    @PublicEndpoint
    static class PublicClassWithProtectedMethod {
        @PlatformScope(allowedRoles = {PlatformRole.KULE_SUPER_ADMIN})
        void adminOnly() {}
    }
}
