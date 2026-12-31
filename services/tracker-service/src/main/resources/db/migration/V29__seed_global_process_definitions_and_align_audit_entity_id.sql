-- V29__seed_global_process_definitions_and_align_audit_entity_id.sql
-- Wave 0 / Wave 1 Tracker Event Policy Foundations (tracker_event_policy_v1.0.0):
-- 1. Ensures tracker.audit_event.entity_id is VARCHAR(160) (idempotent ALTER if still UUID from V24).
-- 2. Seeds global PUBLISHED (org_id IS NULL) process_definition, process_step_definition,
--    and linear SEQUENCE process_step_edge rows for all canonical platform lifecycles:
--    USER_LIFECYCLE, REGISTRATION_LIFECYCLE, CREDIT_REPORT_LIFECYCLE, DEVICE_LIFECYCLE,
--    DIVISION_LIFECYCLE, BRACKET_LIFECYCLE, MATCH_LIFECYCLE, and aligns ASSET_LIFECYCLE / ASSET_ACTION.

SET search_path TO tracker, public;

-- ============================================================================
-- 1. Align tracker.audit_event.entity_id to VARCHAR(160) (matches AuditEvent.java)
-- ============================================================================
DO $$
DECLARE
    v_data_type TEXT;
BEGIN
    SELECT data_type INTO v_data_type
    FROM information_schema.columns
    WHERE table_schema = 'tracker'
      AND table_name = 'audit_event'
      AND column_name = 'entity_id';

    IF v_data_type = 'uuid' THEN
        -- Immutability trigger blocks DDL only for DML; ALTER TABLE works on partitioned parent
        ALTER TABLE tracker.audit_event
            ALTER COLUMN entity_id TYPE VARCHAR(160) USING entity_id::text;
    ELSIF v_data_type = 'character varying' THEN
        ALTER TABLE tracker.audit_event
            ALTER COLUMN entity_id TYPE VARCHAR(160);
    END IF;
END $$;

-- ============================================================================
-- 2. Seed Global PUBLISHED Process Definitions (org_id IS NULL)
-- ============================================================================
DO $$
DECLARE
    v_actor CONSTANT VARCHAR(150) := 'system-flyway-v29';
BEGIN
    INSERT INTO tracker.process_definition (
        org_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, updated_by
    )
    VALUES
        (NULL, 'USER_LIFECYCLE', 'User-Lifecycle',
         'Auth-service user lifecycle: provisioning/invite, activation, group updates, and deactivation.',
         1, 'PUBLISHED', '{"owner_service":"auth-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'REGISTRATION_LIFECYCLE', 'Registration-Lifecycle',
         'Intake-service registration submission lifecycle from submit through edits, swaps, sync, and cancellation.',
         1, 'PUBLISHED', '{"owner_service":"intake-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'ASSET_LIFECYCLE', 'Asset-Lifecycle',
         'Assets-service physical asset (CashBank / TicketBook) custody and reconciliation lifecycle.',
         1, 'PUBLISHED', '{"owner_service":"assets-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'ASSET_ACTION', 'Asset-Action',
         'Assets-service child action timeline linked beneath ASSET_LIFECYCLE.',
         1, 'PUBLISHED', '{"owner_service":"assets-service","hierarchy":"child","parent_code":"ASSET_LIFECYCLE"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'CREDIT_REPORT_LIFECYCLE', 'Credit-Report-Lifecycle',
         'Assets-service credit report slip lifecycle including zero-balance verified slips.',
         1, 'PUBLISHED', '{"owner_service":"assets-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'DEVICE_LIFECYCLE', 'Device-Lifecycle',
         'Assets-service device registration, gate assignment, cascade edits, and decommissioning lifecycle.',
         1, 'PUBLISHED', '{"owner_service":"assets-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'DIVISION_LIFECYCLE', 'Division-Lifecycle',
         'Ringside-service root tournament division lifecycle.',
         1, 'PUBLISHED', '{"owner_service":"ringside-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'BRACKET_LIFECYCLE', 'Bracket-Lifecycle',
         'Ringside-service bracket lifecycle linked beneath DIVISION_LIFECYCLE.',
         1, 'PUBLISHED', '{"owner_service":"ringside-service","hierarchy":"child","parent_code":"DIVISION_LIFECYCLE"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'MATCH_LIFECYCLE', 'Match-Lifecycle',
         'Ringside-service match milestone lifecycle linked beneath BRACKET_LIFECYCLE or DIVISION_LIFECYCLE.',
         1, 'PUBLISHED', '{"owner_service":"ringside-service","hierarchy":"child","parent_code":"BRACKET_LIFECYCLE"}'::jsonb, TRUE, v_actor, v_actor)
    ON CONFLICT (code, version) WHERE org_id IS NULL DO NOTHING;

    -- ========================================================================
    -- 3. Seed Canonical Process Step Definitions (idempotent via uq_process_step_def_key)
    -- ========================================================================
    WITH step_catalog(code, step_key, name, description, step_type, seq_hint) AS (
        VALUES
            -- USER_LIFECYCLE
            ('USER_LIFECYCLE', 'CREATED', 'Created', 'Account provisioned.', 'TASK', 10),
            ('USER_LIFECYCLE', 'INVITED', 'Invited', 'Invitation issued.', 'TASK', 20),
            ('USER_LIFECYCLE', 'ACTIVATED', 'Activated', 'User completed activation or first verified credential setup.', 'TASK', 30),
            ('USER_LIFECYCLE', 'GROUPS_UPDATED', 'Groups Updated', 'Group memberships or direct role/tier grants changed.', 'TASK', 40),
            ('USER_LIFECYCLE', 'DEACTIVATED', 'Deactivated', 'Account disabled or suspended.', 'TASK', 50),
            ('USER_LIFECYCLE', 'REMOVED', 'Removed', 'Account removed from organization.', 'TASK', 60),

            -- REGISTRATION_LIFECYCLE
            ('REGISTRATION_LIFECYCLE', 'SUBMITTED', 'Submitted', 'Registration submission finalized with esignSha256 hash.', 'TASK', 10),
            ('REGISTRATION_LIFECYCLE', 'EDITED', 'Edited', 'Post-submission non-PII delta edit recorded.', 'TASK', 20),
            ('REGISTRATION_LIFECYCLE', 'OPTION_SWAPPED', 'Option Swapped', 'Division, event option, or merchandise item swapped.', 'TASK', 30),
            ('REGISTRATION_LIFECYCLE', 'ADMIN_UPDATED', 'Admin Updated', 'Staff/admin override of status, payment, waiver, or metadata.', 'TASK', 40),
            ('REGISTRATION_LIFECYCLE', 'SYNCED_TO_ASSETS', 'Synced to Assets', 'Milestone sync completed to assets-service.', 'SYSTEM', 50),
            ('REGISTRATION_LIFECYCLE', 'SYNCED_TO_RINGSIDE', 'Synced to Ringside', 'Milestone sync completed to ringside-service.', 'SYSTEM', 60),
            ('REGISTRATION_LIFECYCLE', 'SYNC_FAILED', 'Sync Failed', 'Downstream sync exhausted retries.', 'SYSTEM', 70),
            ('REGISTRATION_LIFECYCLE', 'CANCELLED', 'Cancelled', 'Registration cancelled or refunded.', 'TASK', 80),

            -- ASSET_LIFECYCLE
            ('ASSET_LIFECYCLE', 'CREATED', 'Created', 'Initial asset intake or split child creation.', 'TASK', 10),
            ('ASSET_LIFECYCLE', 'DEPLOYED_TO_GATE', 'Deployed to Gate', 'Assigned to a gate/shift for deployment.', 'TASK', 20),
            ('ASSET_LIFECYCLE', 'ASSIGNED_TO_SELLER', 'Assigned to Seller', 'Handed off to a seller/volunteer.', 'TASK', 30),
            ('ASSET_LIFECYCLE', 'UNASSIGNED', 'Unassigned', 'Returned from seller/gate assignment without reconciliation.', 'TASK', 40),
            ('ASSET_LIFECYCLE', 'SPLIT', 'Split', 'Parent book/bank split into children.', 'TASK', 50),
            ('ASSET_LIFECYCLE', 'EDITED', 'Edited', 'Material post-creation field edit.', 'TASK', 60),
            ('ASSET_LIFECYCLE', 'RETURNED', 'Returned', 'Checked back in at shift end.', 'TASK', 70),
            ('ASSET_LIFECYCLE', 'RETURNED_UNUSED', 'Returned Unused', 'Checked back in untouched at shift end.', 'TASK', 80),
            ('ASSET_LIFECYCLE', 'RECONCILED', 'Reconciled', 'Counted, balanced, and closed out.', 'TASK', 90),
            ('ASSET_LIFECYCLE', 'DAMAGED', 'Damaged', 'Marked damaged, voided, or decommissioned.', 'TASK', 100),

            -- ASSET_ACTION
            ('ASSET_ACTION', 'CREATED', 'Created', 'Initial action or split child creation.', 'TASK', 10),
            ('ASSET_ACTION', 'DEPLOYED_TO_GATE', 'Deployed to Gate', 'Deployed to gate/shift.', 'TASK', 20),
            ('ASSET_ACTION', 'ASSIGNED_TO_SELLER', 'Assigned to Seller', 'Handed off to seller.', 'TASK', 30),
            ('ASSET_ACTION', 'UNASSIGNED', 'Unassigned', 'Unassigned from seller/gate.', 'TASK', 40),
            ('ASSET_ACTION', 'SPLIT', 'Split', 'Split action with boundary cascade edits.', 'TASK', 50),
            ('ASSET_ACTION', 'EDITED', 'Edited', 'Material field edit action.', 'TASK', 60),
            ('ASSET_ACTION', 'RETURNED', 'Returned', 'Returned from shift.', 'TASK', 70),
            ('ASSET_ACTION', 'RETURNED_UNUSED', 'Returned Unused', 'Returned untouched from shift.', 'TASK', 80),
            ('ASSET_ACTION', 'RECONCILED', 'Reconciled', 'Balanced and reconciled.', 'TASK', 90),
            ('ASSET_ACTION', 'DAMAGED', 'Damaged', 'Marked damaged or voided.', 'TASK', 100),

            -- CREDIT_REPORT_LIFECYCLE
            ('CREDIT_REPORT_LIFECYCLE', 'SUBMITTED', 'Submitted', 'Credit report slip submitted.', 'TASK', 10),
            ('CREDIT_REPORT_LIFECYCLE', 'VERIFIED', 'Verified', 'Credit report verified (including $0.00 zero-balance slips).', 'TASK', 20),
            ('CREDIT_REPORT_LIFECYCLE', 'DISPUTED', 'Disputed', 'Credit report discrepancy disputed.', 'TASK', 30),
            ('CREDIT_REPORT_LIFECYCLE', 'RECONCILED', 'Reconciled', 'Credit report reconciled and closed.', 'TASK', 40),
            ('CREDIT_REPORT_LIFECYCLE', 'VOIDED', 'Voided', 'Credit report voided.', 'TASK', 50),

            -- DEVICE_LIFECYCLE
            ('DEVICE_LIFECYCLE', 'REGISTERED', 'Registered', 'Device registered in asset inventory.', 'TASK', 10),
            ('DEVICE_LIFECYCLE', 'ASSIGNED_TO_GATE', 'Assigned to Gate', 'Device assigned to gate/station.', 'TASK', 20),
            ('DEVICE_LIFECYCLE', 'DEVICE_ID_CASCADE_EDITED', 'Device ID Cascade Edited', 'Device identifier cascade edit recorded.', 'TASK', 30),
            ('DEVICE_LIFECYCLE', 'UNASSIGNED', 'Unassigned', 'Device unassigned from gate/station.', 'TASK', 40),
            ('DEVICE_LIFECYCLE', 'DECOMMISSIONED', 'Decommissioned', 'Device decommissioned.', 'TASK', 50),

            -- DIVISION_LIFECYCLE
            ('DIVISION_LIFECYCLE', 'CREATED', 'Created', 'Division created.', 'TASK', 10),
            ('DIVISION_LIFECYCLE', 'ASSIGNED_TO_RING', 'Assigned to Ring', 'Division scheduled to a ring.', 'TASK', 20),
            ('DIVISION_LIFECYCLE', 'ROSTER_SYNCED', 'Roster Synced', 'Division roster synced from intake-service.', 'SYSTEM', 30),
            ('DIVISION_LIFECYCLE', 'ROSTER_CHANGE_RESOLVED', 'Roster Change Resolved', 'Roster merge or conflict resolved.', 'TASK', 40),
            ('DIVISION_LIFECYCLE', 'STARTED_RULES_LOCKED', 'Started (Rules Locked)', 'Division started and ruleset snapshot locked.', 'GATE', 50),
            ('DIVISION_LIFECYCLE', 'DECLARATIONS_LOCKED', 'Declarations Locked', 'Competitor declarations locked.', 'GATE', 60),
            ('DIVISION_LIFECYCLE', 'DECLARATIONS_UNLOCKED', 'Declarations Unlocked', 'Competitor declarations reopened by ring official.', 'GATE', 70),
            ('DIVISION_LIFECYCLE', 'EMERGENCY_RULE_OVERRIDE', 'Emergency Rule Override', 'Mid-division rule override applied.', 'TASK', 80),
            ('DIVISION_LIFECYCLE', 'COMPETITOR_STATUS_OVERRIDDEN', 'Competitor Status Overridden', 'DQ, medical scratch, or manual status override.', 'TASK', 90),
            ('DIVISION_LIFECYCLE', 'COMPLETED', 'Completed', 'Division awards/results finalized.', 'TASK', 100),

            -- BRACKET_LIFECYCLE
            ('BRACKET_LIFECYCLE', 'GENERATED', 'Generated', 'Initial bracket seeded.', 'SYSTEM', 10),
            ('BRACKET_LIFECYCLE', 'MODIFIED', 'Modified', 'Bracket combined, split, reseeded, or swapped.', 'TASK', 20),
            ('BRACKET_LIFECYCLE', 'ROUND_ADVANCED', 'Round Advanced', 'Round or top-K progression milestone.', 'GATE', 30),
            ('BRACKET_LIFECYCLE', 'COMPLETED', 'Completed', 'Bracket finished.', 'TASK', 40),

            -- MATCH_LIFECYCLE
            ('MATCH_LIFECYCLE', 'SCHEDULED', 'Scheduled', 'Match queued.', 'TASK', 10),
            ('MATCH_LIFECYCLE', 'LOADED_ON_RING', 'Loaded on Ring', 'Match loaded onto active ring.', 'TASK', 20),
            ('MATCH_LIFECYCLE', 'STARTED', 'Started', 'Bout or attempt began.', 'TASK', 30),
            ('MATCH_LIFECYCLE', 'COMPLETED', 'Completed', 'Official match outcome rollup.', 'TASK', 40),
            ('MATCH_LIFECYCLE', 'RESULT_OVERRIDDEN', 'Result Overridden', 'Post-completion official score/outcome correction.', 'TASK', 50)
    )
    INSERT INTO tracker.process_step_definition (
        process_def_id, step_key, name, description, step_type, seq_hint,
        created_by, updated_by
    )
    SELECT
        pd.id,
        sc.step_key,
        sc.name,
        sc.description,
        sc.step_type,
        sc.seq_hint,
        v_actor,
        v_actor
    FROM step_catalog sc
    JOIN tracker.process_definition pd
      ON pd.org_id IS NULL
     AND pd.code = sc.code
     AND pd.version = 1
    ON CONFLICT (process_def_id, step_key) DO NOTHING;

    -- ========================================================================
    -- 4. Seed Default Linear SEQUENCE Edges for Global Definitions
    -- ========================================================================
    WITH ordered_steps AS (
        SELECT
            psd.process_def_id,
            psd.id AS from_step_id,
            LEAD(psd.id) OVER (
                PARTITION BY psd.process_def_id
                ORDER BY psd.seq_hint ASC, psd.step_key ASC
            ) AS to_step_id
        FROM tracker.process_step_definition psd
        JOIN tracker.process_definition pd ON pd.id = psd.process_def_id
        WHERE pd.org_id IS NULL
          AND pd.version = 1
          AND pd.code IN (
              'USER_LIFECYCLE', 'REGISTRATION_LIFECYCLE', 'ASSET_LIFECYCLE', 'ASSET_ACTION',
              'CREDIT_REPORT_LIFECYCLE', 'DEVICE_LIFECYCLE',
              'DIVISION_LIFECYCLE', 'BRACKET_LIFECYCLE', 'MATCH_LIFECYCLE'
          )
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT os.process_def_id, os.from_step_id, os.to_step_id, 'SEQUENCE', 0
    FROM ordered_steps os
    WHERE os.to_step_id IS NOT NULL
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;
END $$;
