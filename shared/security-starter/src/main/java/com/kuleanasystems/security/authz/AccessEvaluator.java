package com.kuleanasystems.security.authz;

import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;

import java.util.Arrays;
import java.util.UUID;

/**
 * Central authorization evaluator exposed as the {@code @access} Spring bean for SpEL
 * expressions and invoked by {@link AccessAuthorizationInterceptor}.
 */
public class AccessEvaluator {

    private final SegregationOfDutiesPolicy sodPolicy;

    public AccessEvaluator() {
        this(new SegregationOfDutiesPolicy());
    }

    public AccessEvaluator(SegregationOfDutiesPolicy sodPolicy) {
        this.sodPolicy = (sodPolicy != null) ? sodPolicy : new SegregationOfDutiesPolicy();
    }

    public boolean isSuperAdmin() {
        OrgContext ctx = OrgContextHolder.get();
        return ctx != null && ctx.superAdmin();
    }

    public boolean isOrgAdmin() {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null) {
            return false;
        }
        return ctx.superAdmin()
                || ctx.hasPlatformRole(PlatformRole.ORG_ADMIN)
                || ctx.hasTier(SubApp.ACCESS, AccessTier.ORG_ADMIN);
    }

    public boolean hasPlatformScope(PlatformRole... allowedRoles) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null) {
            return false;
        }
        if (allowedRoles == null || allowedRoles.length == 0) {
            return ctx.superAdmin();
        }
        if (ctx.superAdmin() && Arrays.asList(allowedRoles).contains(PlatformRole.KULE_SUPER_ADMIN)) {
            return true;
        }
        return Arrays.stream(allowedRoles).anyMatch(ctx::hasPlatformRole);
    }

    public boolean hasPlatformScope(PlatformScope annotation) {
        if (annotation == null) {
            return true;
        }
        return hasPlatformScope(annotation.allowedRoles());
    }

    public boolean hasAppAccess(SubApp app, AccessTier minTier) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null || app == null) {
            return false;
        }
        if (ctx.superAdmin()) {
            return true;
        }
        if (app == SubApp.ACCESS && ctx.hasPlatformRole(PlatformRole.ORG_ADMIN)) {
            return true;
        }
        return ctx.hasTier(app, minTier);
    }

    public boolean hasAppAccess(String appCode, String minTier) {
        return SubApp.findByCode(appCode)
                .map(app -> hasAppAccess(app, AccessTier.fromString(minTier)))
                .orElse(false);
    }

    public boolean hasAssetAccess(SubApp app, String resourceType, UUID resourceId, AccessLevel minLevel) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null || app == null) {
            return false;
        }
        if (minLevel == null || minLevel == AccessLevel.NONE) {
            return true;
        }
        if (ctx.superAdmin()) {
            return true;
        }
        return ctx.hasAssetLevel(app, resourceType, resourceId, minLevel);
    }

    public boolean hasAssetAccess(String appCode, String resourceType, UUID resourceId, String minLevel) {
        return SubApp.findByCode(appCode)
                .map(app -> hasAssetAccess(app, resourceType, resourceId, AccessLevel.fromString(minLevel)))
                .orElse(false);
    }

    public boolean hasAccess(RequiresAccess annotation) {
        if (annotation == null) {
            return true;
        }
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null) {
            return false;
        }
        if (!hasAppAccess(annotation.app(), annotation.minTier())) {
            return false;
        }
        if (annotation.minLevel() != AccessLevel.NONE
                && annotation.resourceType() != null
                && !annotation.resourceType().isBlank()) {
            return ctx.hasAnyAssetLevel(annotation.app(), annotation.resourceType(), annotation.minLevel());
        }
        return true;
    }

    public SegregationOfDutiesPolicy getSegregationOfDutiesPolicy() {
        return sodPolicy;
    }
}
