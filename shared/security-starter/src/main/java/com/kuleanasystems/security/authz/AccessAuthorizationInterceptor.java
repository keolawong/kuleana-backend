package com.kuleanasystems.security.authz;

import com.kuleanasystems.security.InternalServiceAuthFilter;
import com.kuleanasystems.security.annotation.AuthenticatedEndpoint;
import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.annotation.PublicEndpoint;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.context.TenantContextFilter;
import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;

/**
 * Spring MVC {@link HandlerInterceptor} enforcing {@link PublicEndpoint},
 * {@link PlatformScope}, and {@link RequiresAccess} annotations on controllers and handlers.
 */
public class AccessAuthorizationInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AccessAuthorizationInterceptor.class);

    private final AccessEvaluator accessEvaluator;

    public AccessAuthorizationInterceptor(AccessEvaluator accessEvaluator) {
        this.accessEvaluator = accessEvaluator;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        // Verified service-to-service requests on /api/internal/** carry ROLE_SERVICE without a user OrgContext
        String requestUri = request.getRequestURI();
        if (requestUri != null
                && requestUri.startsWith(InternalServiceAuthFilter.INTERNAL_PATH_PREFIX)
                && hasServiceRole()) {
            return true;
        }

        // Method-level annotations always take precedence over class-level annotations
        PlatformScope platformScope = findAnnotation(handlerMethod, PlatformScope.class);
        RequiresAccess requiresAccess = findAnnotation(handlerMethod, RequiresAccess.class);
        AuthenticatedEndpoint authenticatedEndpoint = findAnnotation(handlerMethod, AuthenticatedEndpoint.class);
        PublicEndpoint methodPublic = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getMethod(), PublicEndpoint.class);
        PublicEndpoint classPublic = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getBeanType(), PublicEndpoint.class);

        // Explicit method-level @PublicEndpoint bypasses checks; class-level @PublicEndpoint
        // does NOT bypass method-level @PlatformScope, @RequiresAccess, or @AuthenticatedEndpoint (M4)
        boolean methodProtected = AnnotatedElementUtils.hasAnnotation(handlerMethod.getMethod(), PlatformScope.class)
                || AnnotatedElementUtils.hasAnnotation(handlerMethod.getMethod(), RequiresAccess.class)
                || AnnotatedElementUtils.hasAnnotation(handlerMethod.getMethod(), AuthenticatedEndpoint.class);
        if (methodPublic != null || (classPublic != null && !methodProtected)) {
            return true;
        }

        // Deny-by-default for application controllers lacking an explicit access annotation (M4, T1)
        String beanPackage = handlerMethod.getBeanType().getPackageName();
        boolean isAppController = beanPackage.startsWith("com.kuleanasystems.") || beanPackage.startsWith("com.kahua.");
        if (platformScope == null && requiresAccess == null && authenticatedEndpoint == null && isAppController) {
            log.error("SECURITY event=unannotated_controller_denied path={} handler={}",
                    request.getRequestURI(), handlerMethod.getShortLogMessage());
            writeError(response, HttpStatus.FORBIDDEN,
                    "Endpoint denied by default: missing @RequiresAccess, @PlatformScope, @AuthenticatedEndpoint, or @PublicEndpoint.");
            return false;
        }

        if (authenticatedEndpoint != null && platformScope == null && requiresAccess == null) {
            if (OrgContextHolder.get() == null) {
                writeError(response, HttpStatus.UNAUTHORIZED, "Authentication required");
                return false;
            }
            return true;
        }

        // X-Org-Id: all / X-Org-Scope: all is only allowed on @PlatformScope endpoints
        if (TenantContextFilter.isPlatformScopeRequested(request) && platformScope == null) {
            log.warn("SECURITY event=platform_scope_header_on_org_endpoint path={} handler={}",
                    request.getRequestURI(), handlerMethod.getShortLogMessage());
            writeError(response, HttpStatus.FORBIDDEN,
                    "Cross-organization scope ('all') is only allowed on @PlatformScope endpoints");
            return false;
        }

        if (platformScope != null) {
            if (OrgContextHolder.get() == null) {
                writeError(response, HttpStatus.UNAUTHORIZED, "Authentication required");
                return false;
            }
            if (!accessEvaluator.hasPlatformScope(platformScope)) {
                log.warn("SECURITY event=platform_scope_denied userId={} path={}",
                        OrgContextHolder.get().userId(), request.getRequestURI());
                writeError(response, HttpStatus.FORBIDDEN, "Platform scope role required");
                return false;
            }
        }

        if (requiresAccess != null) {
            if (OrgContextHolder.get() == null) {
                writeError(response, HttpStatus.UNAUTHORIZED, "Authentication required");
                return false;
            }
            if (!accessEvaluator.hasAccess(requiresAccess)) {
                log.warn("SECURITY event=access_denied userId={} app={} minTier={} resourceType={} minLevel={} path={}",
                        OrgContextHolder.get().userId(),
                        requiresAccess.app().getCode(),
                        requiresAccess.minTier(),
                        requiresAccess.resourceType(),
                        requiresAccess.minLevel(),
                        request.getRequestURI());
                writeError(response, HttpStatus.FORBIDDEN,
                        "Insufficient access for app '" + requiresAccess.app().getCode()
                                + "' (requires " + requiresAccess.minTier() + ")");
                return false;
            }
        }

        return true;
    }

    private boolean hasServiceRole() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        String serviceAuthority = PlatformRole.SERVICE.asAuthority();
        return auth.getAuthorities().stream()
                .anyMatch(a -> serviceAuthority.equals(a.getAuthority()));
    }

    private <A extends Annotation> A findAnnotation(HandlerMethod handlerMethod, Class<A> annotationType) {
        A methodAnn = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), annotationType);
        if (methodAnn != null) {
            return methodAnn;
        }
        return AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), annotationType);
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
}
