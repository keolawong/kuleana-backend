-- R__grant_role_permissions.sql
-- Repeatable Flyway migration enforcing least-privilege runtime permissions across tracker (and auth)
-- schemas on every migration run, including strict WORM restrictions on audit & control evidence tables.

GRANT USAGE ON SCHEMA tracker TO ${db_app_user};

-- Prevent future tables created by the migration owner from auto-inheriting blanket CRUD
ALTER DEFAULT PRIVILEGES IN SCHEMA tracker REVOKE ALL ON TABLES FROM ${db_app_user};

-- Auth schema: read-only SELECT for tracker runtime (auth-service owns writes to auth.*)
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = 'auth') THEN
        EXECUTE format('GRANT USAGE ON SCHEMA auth TO %I', '${db_app_user}');
        IF '${db_app_user}' NOT IN ('kule_app_rw', 'kule_auth_rw') THEN
            EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON ALL TABLES IN SCHEMA auth FROM %I', '${db_app_user}');
        END IF;
        EXECUTE format('GRANT SELECT ON ALL TABLES IN SCHEMA auth TO %I', '${db_app_user}');
    END IF;
END $$;

-- 1. Operational tables: full CRUD for runtime application role
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tracker TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA tracker TO ${db_app_user};
GRANT EXECUTE ON FUNCTION tracker.ensure_monthly_partitions(INT) TO ${db_app_user};

-- 2. Evidence & versioned control tables: REVOKE DELETE/TRUNCATE (soft-state / append-only only)
REVOKE DELETE, TRUNCATE ON tracker.approval_request FROM ${db_app_user};
REVOKE DELETE, TRUNCATE ON tracker.control_finding FROM ${db_app_user};
REVOKE DELETE, TRUNCATE ON tracker.control_definition FROM ${db_app_user};

-- 3. Strictly append-only tables & all their partitions: SELECT + INSERT ONLY for runtime role
--    (Chain sealing UPDATE on audit_event is reserved exclusively for tracker_audit_sealer)
DO $$
DECLARE
    tbl RECORD;
BEGIN
    FOR tbl IN
        SELECT c.relname
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'tracker'
          AND c.relkind IN ('r', 'p')
          AND (
              c.relname = 'audit_event'
              OR c.relname LIKE 'audit_event_%'
              OR c.relname IN ('audit_checkpoint', 'approval_decision')
              OR c.relname = 'control_evaluation'
              OR c.relname LIKE 'control_evaluation_%'
          )
    LOOP
        EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE ON tracker.%I FROM %I', tbl.relname, '${db_app_user}');
        EXECUTE format('GRANT SELECT, INSERT ON tracker.%I TO %I', tbl.relname, '${db_app_user}');
    END LOOP;
END $$;

-- 4. Dedicated audit sealer role (when provisioned in Neon/prod): exclusive sealing UPDATE + checkpoint INSERT
DO $$
DECLARE
    tbl RECORD;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tracker_audit_sealer') THEN
        GRANT USAGE ON SCHEMA tracker TO tracker_audit_sealer;

        FOR tbl IN
            SELECT c.relname
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = 'tracker'
              AND c.relkind IN ('r', 'p')
              AND (c.relname = 'audit_event' OR c.relname LIKE 'audit_event_%')
        LOOP
            EXECUTE format('REVOKE ALL ON tracker.%I FROM tracker_audit_sealer', tbl.relname);
            EXECUTE format('GRANT SELECT ON tracker.%I TO tracker_audit_sealer', tbl.relname);
            EXECUTE format('GRANT UPDATE (seq, prev_hash, hash, sealed_at) ON tracker.%I TO tracker_audit_sealer', tbl.relname);
        END LOOP;

        REVOKE ALL ON tracker.audit_checkpoint FROM tracker_audit_sealer;
        GRANT SELECT, INSERT ON tracker.audit_checkpoint TO tracker_audit_sealer;
    END IF;

    -- 5. Optional read-only service account (kule_app_ro)
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kule_app_ro') THEN
        GRANT USAGE ON SCHEMA tracker TO kule_app_ro;
        GRANT SELECT ON ALL TABLES IN SCHEMA tracker TO kule_app_ro;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA tracker TO kule_app_ro;
    END IF;
END $$;
