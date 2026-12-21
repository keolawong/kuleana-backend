-- V27__Allow_Global_Process_And_Control_Definitions.sql
-- Enables Hybrid Global (org_id IS NULL) + Per-Org Override definitions for
-- tracker.process_definition and tracker.control_definition while keeping org_id NOT NULL
-- on all runtime/tracking tables (process_instance, process_hop, audit_event,
-- control_evaluation, approval_request, control_finding).

SET search_path TO tracker, public;

-- 1. tracker.process_definition: allow NULL org_id for global shared templates
ALTER TABLE tracker.process_definition
    ALTER COLUMN org_id DROP NOT NULL;

ALTER TABLE tracker.process_definition
    DROP CONSTRAINT IF EXISTS uq_process_definition_org_code_version;

CREATE UNIQUE INDEX IF NOT EXISTS uq_process_def_org_code_ver
    ON tracker.process_definition (org_id, code, version)
    WHERE org_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_process_def_global_code_ver
    ON tracker.process_definition (code, version)
    WHERE org_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_process_def_global_active
    ON tracker.process_definition (code, version DESC)
    WHERE org_id IS NULL AND is_active = TRUE;

-- 2. tracker.control_definition: allow NULL org_id for global shared controls
ALTER TABLE tracker.control_definition
    ALTER COLUMN org_id DROP NOT NULL;

ALTER TABLE tracker.control_definition
    DROP CONSTRAINT IF EXISTS uq_control_definition_org_code_version;

CREATE UNIQUE INDEX IF NOT EXISTS uq_control_def_org_code_ver
    ON tracker.control_definition (org_id, code, version)
    WHERE org_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_control_def_global_code_ver
    ON tracker.control_definition (code, version)
    WHERE org_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_control_def_global_active
    ON tracker.control_definition (process_def_id, step_key)
    WHERE org_id IS NULL AND is_active = TRUE;
