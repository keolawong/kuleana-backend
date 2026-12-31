-- V31__add_profile_updated_and_password_reset_lifecycle.sql
-- Adds PROFILE_UPDATED step to global USER_LIFECYCLE and seeds global PUBLISHED (org_id IS NULL)
-- child process definition PASSWORD_RESET_LIFECYCLE with REQUESTED, COMPLETED, EXPIRED, FAILED
-- steps and branching edges (REQUESTED -> COMPLETED, REQUESTED -> EXPIRED, REQUESTED -> FAILED).

SET search_path TO tracker, public;

DO $$
DECLARE
    v_actor CONSTANT VARCHAR(150) := 'system-flyway-v31';
BEGIN
    -- ========================================================================
    -- 1. Add PROFILE_UPDATED step definition to global USER_LIFECYCLE
    -- ========================================================================
    INSERT INTO tracker.process_step_definition (
        process_def_id, step_key, name, description, step_type, seq_hint,
        created_by, updated_by
    )
    SELECT
        pd.id,
        'PROFILE_UPDATED',
        'Profile Updated',
        'User profile fields updated (zero-PII: field names only, never raw values).',
        'TASK',
        45,
        v_actor,
        v_actor
    FROM tracker.process_definition pd
    WHERE pd.org_id IS NULL
      AND pd.code = 'USER_LIFECYCLE'
      AND pd.version = 1
    ON CONFLICT (process_def_id, step_key) DO NOTHING;

    -- ========================================================================
    -- 2. Seed Global PUBLISHED PASSWORD_RESET_LIFECYCLE (org_id IS NULL)
    -- ========================================================================
    INSERT INTO tracker.process_definition (
        org_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, updated_by
    )
    VALUES
        (NULL, 'PASSWORD_RESET_LIFECYCLE', 'Password-Reset-Lifecycle',
         'Auth-service child password reset lifecycle linked beneath USER_LIFECYCLE.',
         1, 'PUBLISHED',
         '{"owner_service":"auth-service","hierarchy":"child","parent_code":"USER_LIFECYCLE"}'::jsonb,
         TRUE, v_actor, v_actor)
    ON CONFLICT (code, version) WHERE org_id IS NULL DO NOTHING;

    -- ========================================================================
    -- 3. Seed PASSWORD_RESET_LIFECYCLE Step Definitions
    -- ========================================================================
    WITH step_catalog(code, step_key, name, description, step_type, seq_hint) AS (
        VALUES
            ('PASSWORD_RESET_LIFECYCLE', 'REQUESTED', 'Requested', 'Password reset requested (zero-PII reasonCode only).', 'TASK', 10),
            ('PASSWORD_RESET_LIFECYCLE', 'COMPLETED', 'Completed', 'Password reset completed successfully.', 'TASK', 20),
            ('PASSWORD_RESET_LIFECYCLE', 'EXPIRED', 'Expired', 'Password reset link or token expired unused.', 'SYSTEM', 30),
            ('PASSWORD_RESET_LIFECYCLE', 'FAILED', 'Failed', 'Password reset failed.', 'SYSTEM', 40)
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
    -- 4. Seed Branching Edges for PASSWORD_RESET_LIFECYCLE
    --    REQUESTED -> COMPLETED, REQUESTED -> EXPIRED, REQUESTED -> FAILED
    -- ========================================================================
    WITH edge_catalog(from_key, to_key, priority) AS (
        VALUES
            ('REQUESTED', 'COMPLETED', 0),
            ('REQUESTED', 'EXPIRED', 10),
            ('REQUESTED', 'FAILED', 20)
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT
        pd.id,
        fs.id,
        ts.id,
        'BRANCH',
        ec.priority
    FROM edge_catalog ec
    JOIN tracker.process_definition pd
      ON pd.org_id IS NULL
     AND pd.code = 'PASSWORD_RESET_LIFECYCLE'
     AND pd.version = 1
    JOIN tracker.process_step_definition fs
      ON fs.process_def_id = pd.id
     AND fs.step_key = ec.from_key
    JOIN tracker.process_step_definition ts
      ON ts.process_def_id = pd.id
     AND ts.step_key = ec.to_key
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;
END $$;
