package com.kuleanasystems.security.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Explicitly marks a controller or endpoint as requiring any authenticated Kuleana session
 * (e.g. {@code /api/auth/me}, {@code /api/auth/switch-org}) without requiring a specific sub-app tier.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AuthenticatedEndpoint {
}
