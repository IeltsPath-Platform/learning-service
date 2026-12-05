package com.ieltspath.learning.api.controller;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;

import java.lang.reflect.AnnotatedElement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.ieltspath.learning.api.shared.controller.DeadLetterAdminController;
import com.ieltspath.learning.api.study.controller.ActivityStatsController;

class BusinessControllerRoleConventionTest {
    @Test
    void businessEndpointsDoNotGrantSystemAdministratorAccess() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        List<String> violations = new ArrayList<>();

        var candidates = scanner.findCandidateComponents("com.ieltspath.learning.api");
        assertFalse(candidates.isEmpty(), "No controllers found: the scanned package is wrong");

        for (var candidate : candidates) {
            Class<?> controller = Class.forName(candidate.getBeanClassName());
            // Administrators' own views: activity statistics.
            // Dead-letter replay is an operator task on the message broker, not a business capability.
            if (controller == ActivityStatsController.class || controller == DeadLetterAdminController.class) {
                continue;
            }
            check(controller, controller, violations);
            for (var method : controller.getDeclaredMethods()) {
                check(method, controller, violations);
            }
        }

        assertTrue(violations.isEmpty(), () -> "Business controllers must not grant ADMIN: " + violations);
    }

    private static void check(AnnotatedElement element, Class<?> controller, List<String> violations) {
        PreAuthorize authorization = AnnotatedElementUtils.findMergedAnnotation(element, PreAuthorize.class);
        if (authorization != null && authorization.value().contains("ADMIN")) {
            violations.add(controller.getSimpleName() + "#" + element);
        }
    }
}
