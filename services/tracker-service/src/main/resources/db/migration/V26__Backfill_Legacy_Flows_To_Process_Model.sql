-- V26__Backfill_Legacy_Flows_To_Process_Model.sql
-- Idempotent, CTE-based backfill of legacy tracker.flow, tracker.flow_step, tracker.flow_tracking,
-- and tracker.flow_step_tracking into the v2 process model without hardcoded primary key UUIDs.
-- Legacy tables remain intact and readable for the v1 /api/tracking/status adapter shim.

SET search_path TO tracker, public;

DO $$
DECLARE
    v_default_org_id UUID := '00000000-0000-0000-0000-000000000000'::uuid;
    v_inserted       INT := 0;
    v_depth          INT := 0;
BEGIN
    -- 1. Backfill tracker.flow -> tracker.process_definition (version 1, PUBLISHED)
    WITH legacy_flows AS (
        SELECT
            f.id AS legacy_flow_id,
            f.application_id,
            upper(regexp_replace(trim(f.flow_name), '[^A-Za-z0-9]+', '_', 'g')) AS code,
            f.flow_name AS name,
            f.description,
            f.is_active,
            f.created_by,
            f.created_at,
            f.updated_by,
            f.updated_at
        FROM tracker.flow f
    )
    INSERT INTO tracker.process_definition (
        org_id, application_id, code, name, description, version, status,
        schema_jsonb, is_active, created_by, created_at, updated_by, updated_at
    )
    SELECT
        v_default_org_id,
        lf.application_id,
        lf.code,
        lf.name,
        lf.description,
        1,
        'PUBLISHED',
        jsonb_build_object('legacy_flow_id', lf.legacy_flow_id::text),
        lf.is_active,
        lf.created_by,
        lf.created_at,
        lf.updated_by,
        lf.updated_at
    FROM legacy_flows lf
    ON CONFLICT (org_id, code, version) DO NOTHING;

    -- 2. Backfill tracker.flow_step -> tracker.process_step_definition via CTE FK binding
    WITH step_source AS (
        SELECT
            pd.id AS process_def_id,
            fs.id AS legacy_step_id,
            upper(regexp_replace(trim(fs.step_name), '[^A-Za-z0-9]+', '_', 'g')) AS step_key,
            fs.step_name AS name,
            fs.description,
            fs.step_seq_num AS seq_hint,
            fs.created_by,
            fs.created_at,
            fs.updated_by,
            fs.updated_at
        FROM tracker.flow_step fs
        JOIN tracker.process_definition pd
          ON pd.org_id = v_default_org_id
         AND pd.version = 1
         AND pd.schema_jsonb->>'legacy_flow_id' = fs.flow_id::text
    )
    INSERT INTO tracker.process_step_definition (
        process_def_id, step_key, name, description, step_type, seq_hint,
        config_jsonb, created_by, created_at, updated_by, updated_at
    )
    SELECT
        ss.process_def_id,
        ss.step_key,
        ss.name,
        ss.description,
        'TASK',
        ss.seq_hint,
        jsonb_build_object('legacy_flow_step_id', ss.legacy_step_id::text),
        ss.created_by,
        ss.created_at,
        ss.updated_by,
        ss.updated_at
    FROM step_source ss
    ON CONFLICT (process_def_id, step_key) DO NOTHING;

    -- 3. Backfill linear SEQUENCE edges from seq_hint order
    WITH ordered_steps AS (
        SELECT
            psd.process_def_id,
            psd.id AS from_step_id,
            LEAD(psd.id) OVER (PARTITION BY psd.process_def_id ORDER BY psd.seq_hint ASC, psd.created_at ASC) AS to_step_id
        FROM tracker.process_step_definition psd
        JOIN tracker.process_definition pd ON pd.id = psd.process_def_id
        WHERE pd.org_id = v_default_org_id
          AND pd.schema_jsonb ? 'legacy_flow_id'
    )
    INSERT INTO tracker.process_step_edge (process_def_id, from_step_id, to_step_id, edge_type, priority)
    SELECT os.process_def_id, os.from_step_id, os.to_step_id, 'SEQUENCE', 0
    FROM ordered_steps os
    WHERE os.to_step_id IS NOT NULL
    ON CONFLICT (process_def_id, from_step_id, to_step_id, edge_type) DO NOTHING;

    -- 4. Backfill root legacy tracker.flow_tracking rows (parent_id IS NULL)
    WITH root_source AS (
        SELECT
            ft.id AS legacy_ft_id,
            pd.id AS process_def_id,
            pd.code AS process_type,
            ft.external_id,
            ft.status AS legacy_status,
            ft.type AS legacy_type,
            ft.session_id,
            ft.gate_id,
            ft.landing_zone_id,
            ft.created_by,
            ft.created_at,
            ft.updated_by,
            ft.updated_at,
            (SELECT count(*) FROM tracker.process_step_definition psd WHERE psd.process_def_id = pd.id) AS total_steps
        FROM tracker.flow_tracking ft
        JOIN tracker.process_definition pd
          ON pd.org_id = v_default_org_id
         AND pd.version = 1
         AND pd.schema_jsonb->>'legacy_flow_id' = ft.flow_id::text
        WHERE ft.parent_id IS NULL
          AND NOT EXISTS (
              SELECT 1 FROM tracker.process_instance pi
              WHERE pi.org_id = v_default_org_id
                AND pi.metadata_jsonb->>'legacy_flow_tracking_id' = ft.id::text
          )
    ),
    inserted_roots AS (
        INSERT INTO tracker.process_instance (
            org_id, process_def_id, definition_version, process_type, external_id,
            source_service, root_process_id, parent_process_id, depth, path,
            status, control_state, total_steps, started_at, metadata_jsonb,
            created_by, created_at, updated_by, updated_at
        )
        SELECT
            v_default_org_id,
            rs.process_def_id,
            1,
            rs.process_type,
            rs.external_id::text,
            'legacy-tracker',
            gen_random_uuid(), -- normalized to own id immediately below
            NULL,
            0,
            'legacy_root'::ltree, -- normalized to own id ltree immediately below
            CASE upper(coalesce(rs.legacy_status, ''))
                WHEN 'COMPLETED' THEN 'COMPLETED'
                WHEN 'RECONCILED' THEN 'COMPLETED'
                WHEN 'FAILED' THEN 'FAILED'
                WHEN 'CANCELLED' THEN 'CANCELLED'
                WHEN 'INACTIVE' THEN 'CANCELLED'
                ELSE 'RUNNING'
            END,
            'CLEAR',
            rs.total_steps,
            rs.created_at,
            jsonb_strip_nulls(jsonb_build_object(
                'legacy_flow_tracking_id', rs.legacy_ft_id::text,
                'legacy_status', rs.legacy_status,
                'legacy_type', rs.legacy_type,
                'session_id', rs.session_id::text,
                'gate_id', rs.gate_id::text,
                'landing_zone_id', rs.landing_zone_id::text
            )),
            rs.created_by,
            rs.created_at,
            rs.updated_by,
            rs.updated_at
        FROM root_source rs
        RETURNING id, created_at
    )
    UPDATE tracker.process_instance pi
    SET root_process_id = pi.id,
        path = text2ltree(replace(pi.id::text, '-', '_'))
    FROM inserted_roots ir
    WHERE pi.id = ir.id AND pi.created_at = ir.created_at;

    -- 5. Iteratively backfill child legacy tracker.flow_tracking rows level by level (up to depth 10)
    LOOP
        v_depth := v_depth + 1;
        EXIT WHEN v_depth > 10;

        WITH child_source AS (
            SELECT
                ft.id AS legacy_ft_id,
                pd.id AS process_def_id,
                pd.code AS process_type,
                ft.external_id,
                ft.status AS legacy_status,
                ft.type AS legacy_type,
                ft.session_id,
                ft.gate_id,
                ft.landing_zone_id,
                ft.created_by,
                ft.created_at,
                ft.updated_by,
                ft.updated_at,
                parent_pi.id AS parent_process_id,
                parent_pi.created_at AS parent_process_created_at,
                parent_pi.root_process_id,
                parent_pi.path AS parent_path,
                (SELECT count(*) FROM tracker.process_step_definition psd WHERE psd.process_def_id = pd.id) AS total_steps
            FROM tracker.flow_tracking ft
            JOIN tracker.process_instance parent_pi
              ON parent_pi.org_id = v_default_org_id
             AND parent_pi.depth = v_depth - 1
             AND parent_pi.metadata_jsonb->>'legacy_flow_tracking_id' = ft.parent_id::text
            JOIN tracker.process_definition pd
              ON pd.org_id = v_default_org_id
             AND pd.version = 1
             AND pd.schema_jsonb->>'legacy_flow_id' = ft.flow_id::text
            WHERE ft.parent_id IS NOT NULL
              AND NOT EXISTS (
                  SELECT 1 FROM tracker.process_instance existing_pi
                  WHERE existing_pi.org_id = v_default_org_id
                    AND existing_pi.metadata_jsonb->>'legacy_flow_tracking_id' = ft.id::text
              )
        ),
        inserted_children AS (
            INSERT INTO tracker.process_instance (
                org_id, process_def_id, definition_version, process_type, external_id,
                source_service, root_process_id, parent_process_id, parent_process_created_at,
                depth, path, status, control_state, total_steps, started_at, metadata_jsonb,
                created_by, created_at, updated_by, updated_at
            )
            SELECT
                v_default_org_id,
                cs.process_def_id,
                1,
                cs.process_type,
                cs.external_id::text,
                'legacy-tracker',
                cs.root_process_id,
                cs.parent_process_id,
                cs.parent_process_created_at,
                v_depth,
                cs.parent_path, -- appended with own id ltree immediately below
                CASE upper(coalesce(cs.legacy_status, ''))
                    WHEN 'COMPLETED' THEN 'COMPLETED'
                    WHEN 'RECONCILED' THEN 'COMPLETED'
                    WHEN 'FAILED' THEN 'FAILED'
                    WHEN 'CANCELLED' THEN 'CANCELLED'
                    WHEN 'INACTIVE' THEN 'CANCELLED'
                    ELSE 'RUNNING'
                END,
                'CLEAR',
                cs.total_steps,
                cs.created_at,
                jsonb_strip_nulls(jsonb_build_object(
                    'legacy_flow_tracking_id', cs.legacy_ft_id::text,
                    'legacy_status', cs.legacy_status,
                    'legacy_type', cs.legacy_type,
                    'session_id', cs.session_id::text,
                    'gate_id', cs.gate_id::text,
                    'landing_zone_id', cs.landing_zone_id::text
                )),
                cs.created_by,
                cs.created_at,
                cs.updated_by,
                cs.updated_at
            FROM child_source cs
            RETURNING id, created_at
        )
        UPDATE tracker.process_instance pi
        SET path = pi.path || text2ltree(replace(pi.id::text, '-', '_'))
        FROM inserted_children ic
        WHERE pi.id = ic.id AND pi.created_at = ic.created_at;

        GET DIAGNOSTICS v_inserted = ROW_COUNT;
        EXIT WHEN v_inserted = 0;
    END LOOP;

    -- 6. Backfill tracker.flow_step_tracking -> tracker.process_hop
    WITH hop_source AS (
        SELECT
            pi.org_id,
            pi.id AS process_id,
            pi.created_at AS process_created_at,
            pi.root_process_id,
            psd.id AS step_def_id,
            coalesce(psd.step_key, 'LEGACY_STEP') AS step_key,
            ROW_NUMBER() OVER (PARTITION BY pi.id ORDER BY fst.created_at ASC, fst.id ASC) AS hop_seq,
            fst.id AS legacy_fst_id,
            fst.status AS legacy_status,
            fst.message,
            fst.amount,
            fst.count,
            fst.created_by,
            fst.created_at
        FROM tracker.flow_step_tracking fst
        JOIN tracker.process_instance pi
          ON pi.org_id = v_default_org_id
         AND pi.metadata_jsonb->>'legacy_flow_tracking_id' = fst.flow_tracking_id::text
        LEFT JOIN tracker.process_step_definition psd
          ON psd.process_def_id = pi.process_def_id
         AND psd.config_jsonb->>'legacy_flow_step_id' = fst.flow_step_id::text
        WHERE NOT EXISTS (
            SELECT 1 FROM tracker.process_hop ph
            WHERE ph.org_id = v_default_org_id
              AND ph.process_id = pi.id
              AND ph.payload_jsonb->>'legacy_flow_step_tracking_id' = fst.id::text
        )
    )
    INSERT INTO tracker.process_hop (
        org_id, process_id, process_created_at, root_process_id, step_def_id, step_key,
        hop_seq, attempt_no, status, actor_id, actor_type, started_at, completed_at,
        payload_jsonb, created_by, created_at, updated_at
    )
    SELECT
        hs.org_id,
        hs.process_id,
        hs.process_created_at,
        hs.root_process_id,
        hs.step_def_id,
        hs.step_key,
        hs.hop_seq,
        1,
        CASE upper(coalesce(hs.legacy_status, ''))
            WHEN 'FAILED' THEN 'FAILED'
            WHEN 'SKIPPED' THEN 'SKIPPED'
            WHEN 'PENDING' THEN 'PENDING'
            WHEN 'IN_PROGRESS' THEN 'IN_PROGRESS'
            ELSE 'COMPLETED'
        END,
        hs.created_by,
        'USER',
        hs.created_at,
        hs.created_at,
        jsonb_strip_nulls(jsonb_build_object(
            'legacy_flow_step_tracking_id', hs.legacy_fst_id::text,
            'legacy_status', hs.legacy_status,
            'message', hs.message,
            'amount', hs.amount,
            'count', hs.count
        )),
        hs.created_by,
        hs.created_at,
        hs.created_at
    FROM hop_source hs;

    -- 7. Refresh denormalized child_count and failed_child_count on backfilled parents
    WITH child_agg AS (
        SELECT
            parent_process_id,
            parent_process_created_at,
            count(*)::int AS total_children,
            count(*) FILTER (WHERE status = 'FAILED')::int AS failed_children
        FROM tracker.process_instance
        WHERE org_id = v_default_org_id
          AND parent_process_id IS NOT NULL
        GROUP BY parent_process_id, parent_process_created_at
    )
    UPDATE tracker.process_instance pi
    SET child_count = ca.total_children,
        failed_child_count = ca.failed_children
    FROM child_agg ca
    WHERE pi.id = ca.parent_process_id
      AND pi.created_at = ca.parent_process_created_at;
END $$;
