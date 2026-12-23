package com.kuleanasystems.security.context;

import org.springframework.security.access.AccessDeniedException;

/**
 * ThreadLocal holder for the current request's {@link OrgContext}.
 *
 * <p>Always cleared in a {@code finally} block by {@link TenantContextFilter}.</p>
 */
public final class OrgContextHolder {

    private static final ThreadLocal<OrgContext> CONTEXT = new ThreadLocal<>();

    private OrgContextHolder() {
    }

    public static void set(OrgContext context) {
        if (context == null) {
            CONTEXT.remove();
        } else {
            CONTEXT.set(context);
        }
    }

    public static OrgContext get() {
        return CONTEXT.get();
    }

    public static OrgContext require() {
        OrgContext ctx = CONTEXT.get();
        if (ctx == null) {
            throw new AccessDeniedException("Missing organization security context");
        }
        return ctx;
    }

    public static void clear() {
        CONTEXT.remove();
    }
}
