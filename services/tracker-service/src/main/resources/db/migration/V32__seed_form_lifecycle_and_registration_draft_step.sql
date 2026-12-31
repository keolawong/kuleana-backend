-- V32__seed_form_lifecycle_and_registration_draft_step.sql
-- Seeds global PUBLISHED (org_id IS NULL) root process definition FORM_LIFECYCLE
-- (parent of REGISTRATION_LIFECYCLE) and adds DRAFT_SAVED step to REGISTRATION_LIFECYCLE.

SET search_path TO tracker, public;

DO $$
DECLARE
    v_actor CONSTANT VARCHAR(150) := 'system-flyway-v32';
BEGIN
    -- ========================================================================
    -- 1. Seed Global PUBLISHED Root Process Definition: FORM_LIFECYCLE
    -- ========================================================================
    INSERT INTO tracker.process_definition (
        org_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, updated_by
    )
    VALUES
        (NULL, 'FORM_LIFECYCLE', 'Form-Lifecycle',
         'Intake-service root registration form lifecycle under which REGISTRATION_LIFECYCLE submissions roll up.',
         1, 'PUBLISHED', '{"owner_service":"intake-service","hierarchy":"root"}'::jsonb, TRUE, v_actor, v_actor)
    ON CONFLICT (code, version) WHERE org_id IS NULL DO NOTHING;

    -- ========================================================================
    -- 2. Seed FORM_LIFECYCLE Step Definitions
    -- ========================================================================
    WITH step_catalog(code, step_key, name, description, step_type, seq_hint) AS (
        VALUES
            ('FORM_LIFECYCLE', 'CREATED', 'Created', 'Registration form created.', 'TASK', 10),
            ('FORM_LIFECYCLE', 'DRAFT_SAVED', 'Draft Saved', 'Registration form draft saved (zero-PII metadata).', 'TASK', 20),
            ('FORM_LIFECYCLE', 'AGREEMENT_UPDATED', 'Agreement Updated', 'Waiver, agreement, or medical release updated.', 'TASK', 30),
            ('FORM_LIFECYCLE', 'PRICING_UPDATED', 'Pricing Updated', 'Fees, tax, merchandise, quotas, or roles updated.', 'TASK', 40),
            ('FORM_LIFECYCLE', 'PUBLISHED', 'Published', 'Registration form version published.', 'GATE', 50),
            ('FORM_LIFECYCLE', 'ARCHIVED', 'Archived', 'Registration form closed or archived.', 'SYSTEM', 60)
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
    -- 3. Seed Default Linear SEQUENCE Edges for FORM_LIFECYCLE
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
          AND pd.code = 'FORM_LIFECYCLE'
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT os.process_def_id, os.from_step_id, os.to_step_id, 'SEQUENCE', 0
    FROM ordered_steps os
    WHERE os.to_step_id IS NOT NULL
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;

    -- ========================================================================
    -- 4. Add DRAFT_SAVED step to global REGISTRATION_LIFECYCLE + edge to SUBMITTED
    -- ========================================================================
    INSERT INTO tracker.process_step_definition (
        process_def_id, step_key, name, description, step_type, seq_hint,
        created_by, updated_by
    )
    SELECT
        pd.id,
        'DRAFT_SAVED',
        'Draft Saved',
        'Registration submission draft saved before final submission (zero-PII).',
        'TASK',
        5,
        v_actor,
        v_actor
    FROM tracker.process_definition pd
    WHERE pd.org_id IS NULL
      AND pd.code = 'REGISTRATION_LIFECYCLE'
      AND pd.version = 1
    ON CONFLICT (process_def_id, step_key) DO NOTHING;

    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT
        pd.id,
        fs.id,
        ts.id,
        'SEQUENCE',
        0
    FROM tracker.process_definition pd
    JOIN tracker.process_step_definition fs
      ON fs.process_def_id = pd.id
     AND fs.step_key = 'DRAFT_SAVED'
    JOIN tracker.process_step_definition ts
      ON ts.process_def_id = pd.id
     AND ts.step_key = 'SUBMITTED'
    WHERE pd.org_id IS NULL
      AND pd.code = 'REGISTRATION_LIFECYCLE'
      AND pd.version = 1
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;
END $$;
