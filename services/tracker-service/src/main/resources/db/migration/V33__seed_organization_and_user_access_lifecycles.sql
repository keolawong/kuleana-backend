-- V33__seed_organization_and_user_access_lifecycles.sql
-- Seeds global PUBLISHED (org_id IS NULL) root process definition ORGANIZATION_LIFECYCLE
-- and child process definition USER_ACCESS_LIFECYCLE (per-org user access provisioning).

SET search_path TO tracker, public;

DO $$
DECLARE
    v_actor CONSTANT VARCHAR(150) := 'system-flyway-v33';
BEGIN
    -- ========================================================================
    -- 1. Seed Global PUBLISHED ORGANIZATION_LIFECYCLE (org_id IS NULL, root)
    -- ========================================================================
    INSERT INTO tracker.process_definition (
        org_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, updated_by
    )
    VALUES
        (NULL, 'ORGANIZATION_LIFECYCLE', 'Organization-Lifecycle',
         'Auth-service root organization lifecycle under which USER_ACCESS_LIFECYCLE memberships roll up.',
         1, 'PUBLISHED',
         '{"owner_service":"auth-service","hierarchy":"root"}'::jsonb,
         TRUE, v_actor, v_actor)
    ON CONFLICT (code, version) WHERE org_id IS NULL DO NOTHING;

    -- ========================================================================
    -- 2. Seed Global PUBLISHED USER_ACCESS_LIFECYCLE (org_id IS NULL, child)
    -- ========================================================================
    INSERT INTO tracker.process_definition (
        org_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, updated_by
    )
    VALUES
        (NULL, 'USER_ACCESS_LIFECYCLE', 'User-Access-Lifecycle',
         'Auth-service child per-organization user access lifecycle linked beneath ORGANIZATION_LIFECYCLE.',
         1, 'PUBLISHED',
         '{"owner_service":"auth-service","hierarchy":"child","parent_code":"ORGANIZATION_LIFECYCLE"}'::jsonb,
         TRUE, v_actor, v_actor)
    ON CONFLICT (code, version) WHERE org_id IS NULL DO NOTHING;

    -- ========================================================================
    -- 3. Seed Canonical Step Definitions (idempotent via uq_process_step_def_key)
    -- ========================================================================
    WITH step_catalog(code, step_key, name, description, step_type, seq_hint) AS (
        VALUES
            -- ORGANIZATION_LIFECYCLE
            ('ORGANIZATION_LIFECYCLE', 'CREATED', 'Created', 'Organization created with initial released apps.', 'TASK', 10),
            ('ORGANIZATION_LIFECYCLE', 'CONFIGURED', 'Configured', 'Organization settings or metadata updated (zero-PII field names only).', 'TASK', 20),
            ('ORGANIZATION_LIFECYCLE', 'APPS_UPDATED', 'Apps Updated', 'Enabled sub-apps updated for the organization.', 'TASK', 30),
            ('ORGANIZATION_LIFECYCLE', 'SUSPENDED', 'Suspended', 'Organization suspended.', 'SYSTEM', 40),
            ('ORGANIZATION_LIFECYCLE', 'REACTIVATED', 'Reactivated', 'Organization reactivated from suspended state.', 'SYSTEM', 50),

            -- USER_ACCESS_LIFECYCLE
            ('USER_ACCESS_LIFECYCLE', 'PROVISIONED', 'Provisioned', 'User provisioned into organization with initial access groups.', 'TASK', 10),
            ('USER_ACCESS_LIFECYCLE', 'GROUPS_UPDATED', 'Groups Updated', 'User organization group memberships updated.', 'TASK', 20),
            ('USER_ACCESS_LIFECYCLE', 'REVOKED', 'Revoked', 'All user access groups revoked in the organization.', 'SYSTEM', 30)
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
    -- 4. Seed Edges for ORGANIZATION_LIFECYCLE
    -- ========================================================================
    WITH org_edges(from_key, to_key, edge_type, priority) AS (
        VALUES
            ('CREATED', 'CONFIGURED', 'SEQUENCE', 0),
            ('CONFIGURED', 'APPS_UPDATED', 'SEQUENCE', 0),
            ('CREATED', 'SUSPENDED', 'BRANCH', 10),
            ('CONFIGURED', 'SUSPENDED', 'BRANCH', 10),
            ('APPS_UPDATED', 'SUSPENDED', 'BRANCH', 10),
            ('SUSPENDED', 'REACTIVATED', 'BRANCH', 0),
            ('REACTIVATED', 'CONFIGURED', 'BRANCH', 10),
            ('REACTIVATED', 'SUSPENDED', 'BRANCH', 20)
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT
        pd.id,
        fs.id,
        ts.id,
        oe.edge_type,
        oe.priority
    FROM org_edges oe
    JOIN tracker.process_definition pd
      ON pd.org_id IS NULL
     AND pd.code = 'ORGANIZATION_LIFECYCLE'
     AND pd.version = 1
    JOIN tracker.process_step_definition fs
      ON fs.process_def_id = pd.id
     AND fs.step_key = oe.from_key
    JOIN tracker.process_step_definition ts
      ON ts.process_def_id = pd.id
     AND ts.step_key = oe.to_key
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;

    -- ========================================================================
    -- 5. Seed Edges for USER_ACCESS_LIFECYCLE
    -- ========================================================================
    WITH access_edges(from_key, to_key, edge_type, priority) AS (
        VALUES
            ('PROVISIONED', 'GROUPS_UPDATED', 'SEQUENCE', 0),
            ('GROUPS_UPDATED', 'REVOKED', 'BRANCH', 0),
            ('PROVISIONED', 'REVOKED', 'BRANCH', 10),
            ('REVOKED', 'PROVISIONED', 'BRANCH', 0)
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT
        pd.id,
        fs.id,
        ts.id,
        ae.edge_type,
        ae.priority
    FROM access_edges ae
    JOIN tracker.process_definition pd
      ON pd.org_id IS NULL
     AND pd.code = 'USER_ACCESS_LIFECYCLE'
     AND pd.version = 1
    JOIN tracker.process_step_definition fs
      ON fs.process_def_id = pd.id
     AND fs.step_key = ae.from_key
    JOIN tracker.process_step_definition ts
      ON ts.process_def_id = pd.id
     AND ts.step_key = ae.to_key
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;
END $$;
