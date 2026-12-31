-- V30__seed_operation_and_tournament_lifecycles.sql
-- Adds global PUBLISHED (org_id IS NULL) root process definitions, step definitions,
-- and linear SEQUENCE edges for Events (OPERATION_LIFECYCLE) and Tournaments (TOURNAMENT_LIFECYCLE).

SET search_path TO tracker, public;

DO $$
DECLARE
    v_actor CONSTANT VARCHAR(150) := 'system-flyway-v30';
BEGIN
    -- ========================================================================
    -- 1. Seed Global PUBLISHED Root Process Definitions (org_id IS NULL)
    -- ========================================================================
    INSERT INTO tracker.process_definition (
        org_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, updated_by
    )
    VALUES
        (NULL, 'OPERATION_LIFECYCLE', 'Operation-Lifecycle',
         'Assets-service root event/operation lifecycle under which ASSET_LIFECYCLE and CREDIT_REPORT_LIFECYCLE roll up.',
         1, 'PUBLISHED', '{"owner_service":"assets-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor),
        (NULL, 'TOURNAMENT_LIFECYCLE', 'Tournament-Lifecycle',
         'Ringside-service root tournament lifecycle under which DIVISION_LIFECYCLE, BRACKET_LIFECYCLE, and MATCH_LIFECYCLE roll up.',
         1, 'PUBLISHED', '{"owner_service":"ringside-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor)
    ON CONFLICT (code, version) WHERE org_id IS NULL DO NOTHING;

    -- ========================================================================
    -- 2. Seed Canonical Process Step Definitions (idempotent via uq_process_step_def_key)
    -- ========================================================================
    WITH step_catalog(code, step_key, name, description, step_type, seq_hint) AS (
        VALUES
            -- OPERATION_LIFECYCLE
            ('OPERATION_LIFECYCLE', 'CREATED', 'Created', 'Event/operation created.', 'TASK', 10),
            ('OPERATION_LIFECYCLE', 'CONFIGURED', 'Configured', 'Shifts, gates, captains, or asset allocations configured.', 'TASK', 20),
            ('OPERATION_LIFECYCLE', 'ACTIVATED', 'Activated', 'Event/operation activated for live execution.', 'TASK', 30),
            ('OPERATION_LIFECYCLE', 'COMPLETED', 'Completed', 'Event/operation closed out and finalized.', 'TASK', 40),

            -- TOURNAMENT_LIFECYCLE
            ('TOURNAMENT_LIFECYCLE', 'CREATED', 'Created', 'Tournament created.', 'TASK', 10),
            ('TOURNAMENT_LIFECYCLE', 'CONFIGURED', 'Configured', 'Rings, modules, divisions, and rules configured.', 'TASK', 20),
            ('TOURNAMENT_LIFECYCLE', 'STARTED', 'Started', 'Tournament started and live competition underway.', 'TASK', 30),
            ('TOURNAMENT_LIFECYCLE', 'COMPLETED', 'Completed', 'Tournament completed and results finalized.', 'TASK', 40)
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
    -- 3. Seed Default Linear SEQUENCE Edges for Global Root Definitions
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
          AND pd.code IN ('OPERATION_LIFECYCLE', 'TOURNAMENT_LIFECYCLE')
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT os.process_def_id, os.from_step_id, os.to_step_id, 'SEQUENCE', 0
    FROM ordered_steps os
    WHERE os.to_step_id IS NOT NULL
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;
END $$;
