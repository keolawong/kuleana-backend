package com.kuleanasystems.security.authz;

import org.springframework.security.access.AccessDeniedException;

/**
 * Thrown when a user's assigned tiers violate the Segregation of Duties policy
 * (for example, holding {@code AUDITOR} simultaneously with {@code OPERATOR} or {@code APPROVER}).
 */
public class SegregationOfDutiesException extends AccessDeniedException {

    public SegregationOfDutiesException(String message) {
        super(message);
    }
}
