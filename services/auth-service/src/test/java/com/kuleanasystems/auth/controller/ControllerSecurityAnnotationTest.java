package com.kuleanasystems.auth.controller;

import com.kuleanasystems.security.annotation.AuthenticatedEndpoint;
import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.annotation.PublicEndpoint;
import com.kuleanasystems.security.annotation.RequiresAccess;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M4 Deny-by-default guard: fails the build if any auth-service controller handler method
 * lacks an explicit access annotation (@PublicEndpoint, @AuthenticatedEndpoint, @RequiresAccess, or @PlatformScope).
 */
class ControllerSecurityAnnotationTest {

    private static final List<Class<?>> CONTROLLERS = List.of(
            AuthController.class,
            JwksController.class,
            OrgAccessController.class,
            SuperAccessController.class
    );

    @Test
    void everyControllerHandlerHasExplicitSecurityAnnotation() {
        for (Class<?> controller : CONTROLLERS) {
            boolean classAnnotated = hasSecurityAnnotation(controller);
            for (Method method : controller.getDeclaredMethods()) {
                boolean isHandler = AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class);
                if (!isHandler) {
                    continue;
                }
                boolean methodAnnotated = hasSecurityAnnotation(method);
                assertThat(classAnnotated || methodAnnotated)
                        .as("Handler %s#%s must carry @PublicEndpoint, @AuthenticatedEndpoint, @RequiresAccess, or @PlatformScope",
                                controller.getSimpleName(), method.getName())
                        .isTrue();
            }
        }
    }

    private static boolean hasSecurityAnnotation(java.lang.reflect.AnnotatedElement el) {
        return AnnotatedElementUtils.hasAnnotation(el, PublicEndpoint.class)
                || AnnotatedElementUtils.hasAnnotation(el, AuthenticatedEndpoint.class)
                || AnnotatedElementUtils.hasAnnotation(el, RequiresAccess.class)
                || AnnotatedElementUtils.hasAnnotation(el, PlatformScope.class);
    }
}
