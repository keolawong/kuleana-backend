package com.kahua.tracker.security;

import com.kuleanasystems.security.TenantSecurityUtil;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Canonical RBAC, tenant-isolation, and Segregation-of-Duties (SoD) helper for tracker-service.
 */
@Service
public class TrackerAccessService {

    public Set<TrackerRole> resolveCanonicalRoles(Authentication auth) {
        if (auth == null || auth.getAuthorities() == null) {
            return Set.of();
        }
        EnumSet<TrackerRole> roles = EnumSet.noneOf(TrackerRole.class);
        for (GrantedAuthority authority : auth.getAuthorities()) {
            TrackerRole role = TrackerRole.fromAuthority(authority.getAuthority());
            if (role != null) {
                roles.add(role);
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
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        // Check explicit canonical permissions first if carried on principal
        Set<TrackerRole> roles = resolveCanonicalRoles(auth);
        for (TrackerRole role : roles) {
            if (role.hasPermission(permission)) {
                return true;
            }
        }
        // Superadmin gets read-only audit/verify/export for incident response — never APPROVAL_DECIDE (SoD).
        if (TenantSecurityUtil.isSuperAdmin(auth) &&
                (permission == TrackerPermission.AUDIT_READ
                        || permission == TrackerPermission.AUDIT_VERIFY
                        || permission == TrackerPermission.AUDIT_EXPORT)) {
            return true;
        }
        return false;
    }

    public void requirePermission(Authentication auth, TrackerPermission permission) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        enforceRoleSod(auth);
        if (!hasPermission(auth, permission)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Missing required permission: " + permission.name());
        }
    }

    /**
     * Enforces Segregation of Duties at role level:
     * AUDITOR must remain read-only and cannot simultaneously hold OPERATOR, CONTROL_APPROVER, or ADMIN (incl. SUPERADMIN).
     */
    public void enforceRoleSod(Authentication auth) {
        Set<TrackerRole> roles = resolveCanonicalRoles(auth);
        if (roles.contains(TrackerRole.AUDITOR)
                && (roles.contains(TrackerRole.OPERATOR)
                || roles.contains(TrackerRole.CONTROL_APPROVER)
                || roles.contains(TrackerRole.ADMIN))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Segregation of Duties violation: AUDITOR role cannot be combined with OPERATOR, CONTROL_APPROVER, or ADMIN");
        }
    }

    /**
     * Resolves the effective org_id strictly from JWT org authorities and optional X-Org-Id header.
     * Never trusts unvalidated request-body orgIds.
     */
    public UUID requireOrgId(String orgIdHeader, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        if (orgId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "X-Org-Id header is required for organization-scoped operations");
        }
        return orgId;
    }

    public UUID resolveOrgIdAllowingGlobalForSuperAdmin(String orgIdHeader, Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
    }

    public void requireSuperAdmin(Authentication auth, String action) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        enforceRoleSod(auth);
        if (!TenantSecurityUtil.isSuperAdmin(auth)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "SUPERADMIN role required to " + action);
        }
    }

    public String getActorId(Authentication auth) {
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }
}
