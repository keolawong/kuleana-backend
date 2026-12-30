-- V28__reconcile_orgs_and_drop_legacy_tables.sql
-- Wave 1 Tracker Schema Alignment:
-- 1. Drops legacy v1 tracker tables and legacy auth compatibility views.
-- 2. Remaps any orphan sentinel org_id ('00000000-0000-0000-0000-000000000000') from V26
--    to the canonical default organization in auth.organizations (WHERE is_default = true).
-- 3. Adds cross-schema FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT
--    to org-scoped tracker v2 tables when auth.organizations is present in the database.

SET search_path TO tracker, public;

-- ============================================================================
-- 1. Drop Legacy Auth Compatibility Views / Tables (from V1–V15 / V17 / V19)
-- ============================================================================
DO $$
DECLARE
    v_name TEXT;
    v_kind CHAR;
BEGIN
    FOREACH v_name IN ARRAY ARRAY[
        'user_applications', 'role_pages', 'role_permissions', 'user_roles',
        'user_security_questions', 'pages', 'permissions', 'roles', 'users'
    ] LOOP
        SELECT c.relkind INTO v_kind
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'tracker' AND c.relname = v_name;

        IF v_kind = 'v' THEN
            EXECUTE format('DROP VIEW IF EXISTS tracker.%I CASCADE', v_name);
        ELSIF v_kind IN ('r', 'p') THEN
            EXECUTE format('DROP TABLE IF EXISTS tracker.%I CASCADE', v_name);
        END IF;
    END LOOP;
END $$;

-- ============================================================================
-- 2. Drop Legacy v1 Tracker Tables (replaced by v2 process_* & audit_* model)
-- ============================================================================
DROP TABLE IF EXISTS tracker.tracking_landing_zone CASCADE;
DROP TABLE IF EXISTS tracker.flow_step_tracking CASCADE;
DROP TABLE IF EXISTS tracker.flow_tracking CASCADE;
DROP TABLE IF EXISTS tracker.flow_step CASCADE;
DROP TABLE IF EXISTS tracker.flow CASCADE;
DROP TABLE IF EXISTS tracker.application CASCADE;

-- ============================================================================
-- 3. Reconcile Orphan Sentinel Org ID & Enforce Cross-Schema FKs to auth.organizations
-- ============================================================================
DO $$
DECLARE
    v_orphan_org_id  CONSTANT UUID := '00000000-0000-0000-0000-000000000000'::uuid;
    v_default_org_id UUID;
BEGIN
    IF to_regclass('auth.organizations') IS NULL THEN
        RAISE NOTICE 'auth.organizations not found in this database (standalone tracker test DB); skipping org remap and cross-schema FKs.';
        RETURN;
    END IF;

    SELECT id INTO v_default_org_id
    FROM auth.organizations
    WHERE is_default = true
    ORDER BY created_at ASC
    LIMIT 1;

    IF v_default_org_id IS NULL THEN
        SELECT id INTO v_default_org_id
        FROM auth.organizations
        ORDER BY created_at ASC
        LIMIT 1;
    END IF;

    IF v_default_org_id IS NOT NULL THEN
        -- Remap mutable v2 tables away from the V26 sentinel UUID
        UPDATE tracker.process_definition
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        UPDATE tracker.process_instance
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        UPDATE tracker.process_hop
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        UPDATE tracker.control_definition
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        UPDATE tracker.control_finding
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        UPDATE tracker.audit_outbox
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        UPDATE tracker.stream_event
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        -- Merge or remap KPI snapshot row if orphan row exists
        IF EXISTS (SELECT 1 FROM tracker.dashboard_kpi_snapshot WHERE org_id = v_orphan_org_id) THEN
            IF EXISTS (SELECT 1 FROM tracker.dashboard_kpi_snapshot WHERE org_id = v_default_org_id) THEN
                DELETE FROM tracker.dashboard_kpi_snapshot WHERE org_id = v_orphan_org_id;
            ELSE
                UPDATE tracker.dashboard_kpi_snapshot
                SET org_id = v_default_org_id
                WHERE org_id = v_orphan_org_id;
            END IF;
        END IF;

        -- Remap hourly metrics where no conflict exists, drop colliding orphan buckets
        DELETE FROM tracker.dashboard_metrics_hourly orphan_row
        WHERE orphan_row.org_id = v_orphan_org_id
          AND EXISTS (
              SELECT 1 FROM tracker.dashboard_metrics_hourly target_row
              WHERE target_row.org_id = v_default_org_id
                AND target_row.bucket_hour = orphan_row.bucket_hour
                AND target_row.process_def_id = orphan_row.process_def_id
          );

        UPDATE tracker.dashboard_metrics_hourly
        SET org_id = v_default_org_id
        WHERE org_id = v_orphan_org_id;

        -- Remap append-only evidence tables ONLY if orphan rows actually exist
        IF EXISTS (SELECT 1 FROM tracker.audit_event WHERE org_id = v_orphan_org_id) THEN
            ALTER TABLE tracker.audit_event DISABLE TRIGGER trg_audit_event_immutable_row;
            UPDATE tracker.audit_event SET org_id = v_default_org_id WHERE org_id = v_orphan_org_id;
            ALTER TABLE tracker.audit_event ENABLE TRIGGER trg_audit_event_immutable_row;
        END IF;

        IF EXISTS (SELECT 1 FROM tracker.audit_checkpoint WHERE org_id = v_orphan_org_id) THEN
            ALTER TABLE tracker.audit_checkpoint DISABLE TRIGGER trg_audit_checkpoint_immutable_row;
            UPDATE tracker.audit_checkpoint SET org_id = v_default_org_id WHERE org_id = v_orphan_org_id;
            ALTER TABLE tracker.audit_checkpoint ENABLE TRIGGER trg_audit_checkpoint_immutable_row;
        END IF;

        IF EXISTS (SELECT 1 FROM tracker.control_evaluation WHERE org_id = v_orphan_org_id) THEN
            ALTER TABLE tracker.control_evaluation DISABLE TRIGGER trg_control_evaluation_immutable_row;
            UPDATE tracker.control_evaluation SET org_id = v_default_org_id WHERE org_id = v_orphan_org_id;
            ALTER TABLE tracker.control_evaluation ENABLE TRIGGER trg_control_evaluation_immutable_row;
        END IF;

        IF EXISTS (SELECT 1 FROM tracker.approval_request WHERE org_id = v_orphan_org_id) THEN
            ALTER TABLE tracker.approval_request DISABLE TRIGGER trg_approval_request_immutable_row;
            UPDATE tracker.approval_request SET org_id = v_default_org_id WHERE org_id = v_orphan_org_id;
            ALTER TABLE tracker.approval_request ENABLE TRIGGER trg_approval_request_immutable_row;
        END IF;

        IF EXISTS (SELECT 1 FROM tracker.approval_decision WHERE org_id = v_orphan_org_id) THEN
            ALTER TABLE tracker.approval_decision DISABLE TRIGGER trg_approval_decision_immutable_row;
            UPDATE tracker.approval_decision SET org_id = v_default_org_id WHERE org_id = v_orphan_org_id;
            ALTER TABLE tracker.approval_decision ENABLE TRIGGER trg_approval_decision_immutable_row;
        END IF;
    END IF;

    -- Add cross-schema FKs to auth.organizations(id) ON DELETE RESTRICT
    -- (PostgreSQL permits NULL org_id on global templates in process_definition & control_definition)
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_process_definition_org') THEN
        ALTER TABLE tracker.process_definition
            ADD CONSTRAINT fk_process_definition_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_process_instance_org') THEN
        ALTER TABLE tracker.process_instance
            ADD CONSTRAINT fk_process_instance_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_process_hop_org') THEN
        ALTER TABLE tracker.process_hop
            ADD CONSTRAINT fk_process_hop_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_audit_event_org') THEN
        ALTER TABLE tracker.audit_event
            ADD CONSTRAINT fk_audit_event_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_audit_checkpoint_org') THEN
        ALTER TABLE tracker.audit_checkpoint
            ADD CONSTRAINT fk_audit_checkpoint_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_control_definition_org') THEN
        ALTER TABLE tracker.control_definition
            ADD CONSTRAINT fk_control_definition_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_control_evaluation_org') THEN
        ALTER TABLE tracker.control_evaluation
            ADD CONSTRAINT fk_control_evaluation_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_approval_request_org') THEN
        ALTER TABLE tracker.approval_request
            ADD CONSTRAINT fk_approval_request_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_approval_decision_org') THEN
        ALTER TABLE tracker.approval_decision
            ADD CONSTRAINT fk_approval_decision_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_control_finding_org') THEN
        ALTER TABLE tracker.control_finding
            ADD CONSTRAINT fk_control_finding_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_audit_outbox_org') THEN
        ALTER TABLE tracker.audit_outbox
            ADD CONSTRAINT fk_audit_outbox_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_stream_event_org') THEN
        ALTER TABLE tracker.stream_event
            ADD CONSTRAINT fk_stream_event_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_dashboard_kpi_snapshot_org') THEN
        ALTER TABLE tracker.dashboard_kpi_snapshot
            ADD CONSTRAINT fk_dashboard_kpi_snapshot_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_dashboard_metrics_hourly_org') THEN
        ALTER TABLE tracker.dashboard_metrics_hourly
            ADD CONSTRAINT fk_dashboard_metrics_hourly_org
            FOREIGN KEY (org_id) REFERENCES auth.organizations(id) ON DELETE RESTRICT;
    END IF;
END $$;
