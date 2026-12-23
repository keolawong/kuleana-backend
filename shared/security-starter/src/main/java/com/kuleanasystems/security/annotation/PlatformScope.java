package com.kuleanasystems.security.annotation;

import com.kuleanasystems.security.model.PlatformRole;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller or endpoint as platform-scoped (cross-organization / Kuleana administration).
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface PlatformScope {

    PlatformRole[] allowedRoles() default {PlatformRole.KULE_SUPER_ADMIN};
}
