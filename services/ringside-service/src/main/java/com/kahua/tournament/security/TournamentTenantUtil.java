package com.kahua.tournament.security;

import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/**
 * Multi-tenant org resolution helper for ringside-service derived from {@link OrgContextHolder}.
 */
public final class TournamentTenantUtil {

    private TournamentTenantUtil() {
    }

    public static UUID resolveEffectiveOrgId(String orgIdHeader) {
        OrgContext ctx = OrgContextHolder.get();
        if (ctx == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Authentication required");
        }
        if (orgIdHeader != null && !orgIdHeader.isBlank() && !"all".equalsIgnoreCase(orgIdHeader.trim())) {
            UUID requestedOrgId;
            try {
                requestedOrgId = UUID.fromString(orgIdHeader.trim());
            } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid organization ID format: " + orgIdHeader);
            }
            if (!ctx.superAdmin() && !requestedOrgId.equals(ctx.activeOrgId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to organization: " + requestedOrgId);
            }
            return requestedOrgId;
        }
        return ctx.activeOrgId();
    }
}
