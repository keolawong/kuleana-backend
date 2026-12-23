package com.kahua.tracker.security;

import com.kuleanasystems.security.authz.SegregationOfDutiesException;
import com.kuleanasystems.security.authz.SegregationOfDutiesPolicy;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Canonical RBAC, tenant-isolation, and Segregation-of-Duties (SoD) helper for tracker-service,
 * wired to {@link OrgContextHolder} and {@link SegregationOfDutiesPolicy} from {@code shared:security-starter}.
 */
@Service
public class TrackerAccessService {

    private final SegregationOfDutiesPolicy sodPolicy;

    public TrackerAccessService() {
        this(new SegregationOfDutiesPolicy());
    }

    public TrackerAccessService(SegregationOfDutiesPolicy sodPolicy) {
        this.sodPolicy = (sodPolicy != null) ? sodPolicy : new SegregationOfDutiesPolicy();
    }

    public Set<TrackerRole> resolveCanonicalRoles(Authentication auth) {
        EnumSet<TrackerRole> roles = EnumSet.noneOf(TrackerRole.class);
        OrgContext ctx = OrgContextHolder.get();
        if (ctx != null) {
            AccessTier trackerTier = ctx.getTier(SubApp.TRACKER);
            if (trackerTier != null) {
                roles.add(mapTierToTrackerRole(trackerTier));
            }
            if (ctx.superAdmin() || ctx.hasPlatformRole(PlatformRole.KULE_SUPER_ADMIN)) {
                roles.add(TrackerRole.ADMIN);
            }
        }
        if (auth != null && auth.getAuthorities() != null) {
            for (GrantedAuthority authority : auth.getAuthorities()) {
                TrackerRole role = TrackerRole.fromAuthority(authority.getAuthority());
                if (role != null) {
                    roles.add(role);
                }
            }
        }
        return roles;
    }

    public List<String> resolveCanonicalRoleNames(Authentication auth) {
        return resolveCanonicalRoles(auth).stream()
                .map(Enum::name)
                .sorted()
                .toList();
    }

    public boolean hasPermission(Authentication auth, TrackerPermission permission) {
        OrgContext ctx = OrgContextHolder.get();
        boolean isAuthenticated = (ctx != null) || (auth != null && auth.isAuthenticated());
        if (!isAuthenticated) {
            return false;
        }

        // 1. Evaluate OrgContext tiers and assetGrants first
        if (ctx != null) {
            if (hasOrgContextPermission(ctx, permission)) {
                return true;
            }
        }

        // 2. Fallback to canonical TrackerRole authorities (e.g., direct unit tests / legacy authority mapping)
        Set<TrackerRole> roles = resolveCanonicalRoles(auth);
        for (TrackerRole role : roles) {
            if (role.hasPermission(permission)) {
                return true;
            }
        }

        // SuperAdmin gets read-only audit/verify/export for incident response — never APPROVAL_DECIDE (SoD).
        if (isSuperAdmin(auth, ctx) &&
                (permission == TrackerPermission.AUDIT_READ
                        || permission == TrackerPermission.AUDIT_VERIFY
                        || permission == TrackerPermission.AUDIT_EXPORT)) {
            return true;
        }
        return false;
    }

    public void requirePermission(Authentication auth, TrackerPermission permission) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null && (auth == null || !auth.isAuthenticated())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        enforceRoleSod(auth);
        if (!hasPermission(auth, permission)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Missing required permission: " + permission.name());
        }
    }

    /**
     * Enforces Segregation of Duties via {@link SegregationOfDutiesPolicy}:
     * AUDITOR must remain read-only and cannot simultaneously hold OPERATOR, MANAGER, APPROVER, or ADMIN.
     */
    public void enforceRoleSod(Authentication auth) {
        EnumSet<AccessTier> effectiveTiers = EnumSet.noneOf(AccessTier.class);
        OrgContext ctx = OrgContextHolder.get();
        if (ctx != null) {
            AccessTier trackerTier = ctx.getTier(SubApp.TRACKER);
            if (trackerTier != null) {
                effectiveTiers.add(trackerTier);
            }
        }

        Set<TrackerRole> roles = resolveCanonicalRoles(auth);
        for (TrackerRole role : roles) {
            effectiveTiers.add(mapTrackerRoleToTier(role));
        }

        try {
            sodPolicy.validateNoConflict(effectiveTiers, "tracker");
        } catch (SegregationOfDutiesException ex) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ex.getMessage(), ex);
        }

        if (roles.contains(TrackerRole.AUDITOR) && roles.contains(TrackerRole.ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Segregation of Duties violation: AUDITOR role cannot be combined with ADMIN");
        }
    }

    /**
     * Resolves the active organization ID strictly from {@link OrgContextHolder}
     * (populated and validated by {@code TenantContextFilter}).
     */
    public UUID requireOrgId() {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (ctx.activeOrgId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Active organization context is required for organization-scoped operations");
        }
        return ctx.activeOrgId();
    }

    public void requireSuperAdmin(Authentication auth, String action) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null && (auth == null || !auth.isAuthenticated())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        enforceRoleSod(auth);
        if (!isSuperAdmin(auth, ctx)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "KULE_SUPER_ADMIN role required to " + action);
        }
    }

    public String getActorId(Authentication auth) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx != null && ctx.username() != null && !ctx.username().isBlank()) {
            return ctx.username();
        }
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }

    private boolean isSuperAdmin(Authentication auth, OrgContext ctx) {
        if (ctx != null && (ctx.superAdmin() || ctx.hasPlatformRole(PlatformRole.KULE_SUPER_ADMIN))) {
            return true;
        }
        if (auth != null && auth.getAuthorities() != null) {
            return auth.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .anyMatch(a -> PlatformRole.KULE_SUPER_ADMIN.asAuthority().equalsIgnoreCase(a)
                            || "ROLE_SUPERADMIN".equalsIgnoreCase(a));
        }
        return false;
    }

    private boolean hasOrgContextPermission(OrgContext ctx, TrackerPermission permission) {
        AccessTier tier = ctx.getTier(SubApp.TRACKER);

        if (permission == TrackerPermission.APPROVAL_DECIDE) {
            // Preserve four-eyes SoD: superAdmin alone does not imply APPROVAL_DECIDE
            // unless explicitly granted APPROVER/ORG_ADMIN tier or an explicit APPROVE asset grant.
            if (tier == AccessTier.APPROVER || tier == AccessTier.ORG_ADMIN) {
                return true;
            }
            return ctx.assetGrants().stream()
                    .filter(g -> SubApp.TRACKER.getCode().equalsIgnoreCase(g.app())
                            && ("approval".equalsIgnoreCase(g.resourceType())
                            || "control".equalsIgnoreCase(g.resourceType())))
                    .anyMatch(g -> g.satisfies(AccessLevel.APPROVE));
        }

        if (ctx.superAdmin()) {
            return true;
        }

        if (tier != null && tierSatisfiesPermission(tier, permission)) {
            return true;
        }

        return switch (permission) {
            case PROCESS_READ -> ctx.hasAnyAssetLevel(SubApp.TRACKER, "process", AccessLevel.READ);
            case PROCESS_WRITE, PROCESS_TRANSITION, PROCESS_OVERRIDE_REQUEST, INGEST_WRITE ->
                    ctx.hasAnyAssetLevel(SubApp.TRACKER, "process", AccessLevel.WRITE);
            case CONTROL_READ -> ctx.hasAnyAssetLevel(SubApp.TRACKER, "control", AccessLevel.READ);
            case CONTROL_MANAGE -> ctx.hasAnyAssetLevel(SubApp.TRACKER, "control", AccessLevel.MANAGE);
            case DEFINITION_READ -> ctx.hasAnyAssetLevel(SubApp.TRACKER, "definition", AccessLevel.READ);
            case DEFINITION_MANAGE -> ctx.hasAnyAssetLevel(SubApp.TRACKER, "definition", AccessLevel.MANAGE);
            case AUDIT_READ, AUDIT_VERIFY, AUDIT_EXPORT ->
                    ctx.hasAnyAssetLevel(SubApp.TRACKER, "audit", AccessLevel.READ);
            default -> false;
        };
    }

    private boolean tierSatisfiesPermission(AccessTier tier, TrackerPermission permission) {
        return switch (permission) {
            case PROCESS_READ, CONTROL_READ, DEFINITION_READ -> tier.satisfies(AccessTier.VIEWER);
            case PROCESS_WRITE, PROCESS_TRANSITION, PROCESS_OVERRIDE_REQUEST, INGEST_WRITE ->
                    tier.satisfies(AccessTier.OPERATOR);
            case CONTROL_MANAGE, DEFINITION_MANAGE -> tier.satisfies(AccessTier.MANAGER);
            case APPROVAL_DECIDE -> tier.satisfies(AccessTier.APPROVER);
            case AUDIT_READ, AUDIT_VERIFY, AUDIT_EXPORT -> tier.satisfies(AccessTier.AUDITOR);
        };
    }

    private TrackerRole mapTierToTrackerRole(AccessTier tier) {
        return switch (tier) {
            case VIEWER -> TrackerRole.VIEWER;
            case OPERATOR, MANAGER -> TrackerRole.OPERATOR;
            case APPROVER -> TrackerRole.CONTROL_APPROVER;
            case AUDITOR -> TrackerRole.AUDITOR;
            case ORG_ADMIN -> TrackerRole.ADMIN;
        };
    }

    private AccessTier mapTrackerRoleToTier(TrackerRole role) {
        return switch (role) {
            case VIEWER -> AccessTier.VIEWER;
            case OPERATOR -> AccessTier.OPERATOR;
            case CONTROL_APPROVER -> AccessTier.APPROVER;
            case AUDITOR -> AccessTier.AUDITOR;
            case ADMIN -> AccessTier.ORG_ADMIN;
        };
    }
}
