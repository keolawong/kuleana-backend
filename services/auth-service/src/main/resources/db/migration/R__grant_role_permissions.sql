-- R__grant_role_permissions.sql
-- Repeatable Flyway migration enforcing least-privilege runtime permissions on the auth schema
-- across all environments (Neon, Cloud Run, local dev), including append-only WORM enforcement
-- on auth.access_audit_log.

GRANT USAGE ON SCHEMA auth TO ${db_app_user};

-- Operational tables: CRUD for auth-service runtime role
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA auth TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA auth TO ${db_app_user};

-- Strictly append-only access audit ledger: SELECT + INSERT only
DO $$
BEGIN
    IF to_regclass('auth.access_audit_log') IS NOT NULL THEN
        EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE ON auth.access_audit_log FROM %I', '${db_app_user}');
        EXECUTE format('GRANT SELECT, INSERT ON auth.access_audit_log TO %I', '${db_app_user}');
    END IF;

    -- Optional read-only service account (kule_app_ro)
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kule_app_ro') THEN
        GRANT USAGE ON SCHEMA auth TO kule_app_ro;
        GRANT SELECT ON ALL TABLES IN SCHEMA auth TO kule_app_ro;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA auth TO kule_app_ro;
    END IF;
END $$;
