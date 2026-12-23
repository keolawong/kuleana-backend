package com.kuleanasystems.security.context;

import com.kuleanasystems.security.annotation.PlatformScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Filter running after JWT authentication that populates {@link OrgContextHolder} and
 * strictly enforces {@code X-Org-Id} / {@code X-Org-Scope} consistency against the verified JWT.
 *
 * <p>Never falls back silently to a "first organization". Always clears {@link OrgContextHolder}
 * in a {@code finally} block.</p>
 */
public class TenantContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);

    public static final String HEADER_ORG_ID = "X-Org-Id";
    public static final String HEADER_ORG_SCOPE = "X-Org-Scope";
    public static final String PLATFORM_SCOPE_ATTR = "kuleana.platformScopeRequested";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            OrgContext orgContext = extractOrgContext();
            if (orgContext == null) {
                filterChain.doFilter(request, response);
                return;
            }

            String orgIdHeader = request.getHeader(HEADER_ORG_ID);
            String orgScopeHeader = request.getHeader(HEADER_ORG_SCOPE);

            // Handle explicit cross-org "all" scope
            if ("all".equalsIgnoreCase(trimOrNull(orgIdHeader)) || "all".equalsIgnoreCase(trimOrNull(orgScopeHeader))) {
                if (!orgContext.superAdmin()) {
                    log.warn("SECURITY event=org_scope_all_denied userId={} username={} activeOrg={} path={} method={}",
                            orgContext.userId(), orgContext.username(), orgContext.activeOrgId(),
                            request.getRequestURI(), request.getMethod());
                    writeError(response, HttpStatus.FORBIDDEN,
                            "Cross-organization scope ('all') is restricted to Kule Super Admin");
                    return;
                }
                request.setAttribute(PLATFORM_SCOPE_ATTR, Boolean.TRUE);
                // Keep activeOrgId null in platform scope mode (actual endpoint access enforced by @PlatformScope)
                OrgContext platformContext = new OrgContext(
                        orgContext.userId(),
                        orgContext.username(),
                        null,
                        orgContext.actAs(),
                        true,
                        orgContext.platformRoles(),
                        orgContext.appTiers(),
                        orgContext.assetGrants()
                );
                OrgContextHolder.set(platformContext);
                filterChain.doFilter(request, response);
                return;
            }

            // Validate X-Org-Id header if present
            if (StringUtils.hasText(orgIdHeader)) {
                UUID requestedOrgId;
                try {
                    requestedOrgId = UUID.fromString(orgIdHeader.trim());
                } catch (IllegalArgumentException ex) {
                    log.warn("SECURITY event=invalid_org_header userId={} headerOrg={} path={}",
                            orgContext.userId(), orgIdHeader, request.getRequestURI());
                    writeError(response, HttpStatus.BAD_REQUEST, "Invalid X-Org-Id header format; expected UUID");
                    return;
                }

                if (orgContext.activeOrgId() == null || !requestedOrgId.equals(orgContext.activeOrgId())) {
                    log.warn("SECURITY event=org_header_mismatch userId={} username={} tokenOrg={} headerOrg={} superAdmin={} path={} method={}",
                            orgContext.userId(), orgContext.username(), orgContext.activeOrgId(),
                            requestedOrgId, orgContext.superAdmin(), request.getRequestURI(), request.getMethod());
                    writeError(response, HttpStatus.FORBIDDEN,
                            "X-Org-Id header does not match token activeOrg. Call POST /api/auth/switch-org first.");
                    return;
                }
            }

            // Non-superadmin users must always carry an activeOrgId (no silent fallback)
            if (!orgContext.superAdmin() && orgContext.activeOrgId() == null) {
                log.warn("SECURITY event=missing_active_org userId={} username={} path={}",
                        orgContext.userId(), orgContext.username(), request.getRequestURI());
                writeError(response, HttpStatus.FORBIDDEN, "Token does not specify an active organization");
                return;
            }

            OrgContextHolder.set(orgContext);
            filterChain.doFilter(request, response);
        } finally {
            OrgContextHolder.clear();
        }
    }

    private OrgContext extractOrgContext() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        if (auth.getDetails() instanceof OrgContext ctx) {
            return ctx;
        }
        if (auth.getPrincipal() instanceof OrgContext ctx) {
            return ctx;
        }
        return null;
    }

    private String trimOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void writeError(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String escaped = message.replace("\\", "\\\\").replace("\"", "\\\"");
        response.getWriter().write(
                "{\"status\":" + status.value() + ",\"error\":\"" + status.getReasonPhrase()
                        + "\",\"message\":\"" + escaped + "\"}"
        );
    }

    /**
     * Convenience helper to check if a request asked for {@code X-Org-Id: all} / {@code X-Org-Scope: all}.
     */
    public static boolean isPlatformScopeRequested(HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(PLATFORM_SCOPE_ATTR));
    }

    /**
     * Marker reference so IDE keeps {@link PlatformScope} linkage visible.
     */
    static Class<PlatformScope> platformScopeAnnotation() {
        return PlatformScope.class;
    }
}
