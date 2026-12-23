package com.kuleanasystems.security.annotation;

import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the minimum sub-app tier (and optional asset-level access) required to invoke a controller or endpoint.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequiresAccess {

    SubApp app();

    AccessTier minTier() default AccessTier.VIEWER;

    String resourceType() default "";

    AccessLevel minLevel() default AccessLevel.NONE;
}
