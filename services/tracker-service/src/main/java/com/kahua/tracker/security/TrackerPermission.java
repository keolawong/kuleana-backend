package com.kahua.tracker.security;

/**
 * Fine-grained canonical permissions enforced across tracker-service v2 APIs.
 */
public enum TrackerPermission {
    PROCESS_READ,
    PROCESS_WRITE,
    PROCESS_TRANSITION,
    PROCESS_OVERRIDE_REQUEST,
    APPROVAL_DECIDE,
    CONTROL_READ,
    CONTROL_MANAGE,
    AUDIT_READ,
    AUDIT_VERIFY,
    AUDIT_EXPORT,
    DEFINITION_READ,
    DEFINITION_MANAGE,
    INGEST_WRITE
}
