-- R__grant_role_permissions.sql
-- Repeatable Flyway migration enforcing least-privilege runtime permissions across registration (and auth)
-- schemas on every migration run.

GRANT USAGE ON SCHEMA registration TO ${db_app_user};

ALTER DEFAULT PRIVILEGES IN SCHEMA registration REVOKE ALL ON TABLES FROM ${db_app_user};

-- Auth schema: read-only SELECT for intake runtime (auth-service owns writes to auth.*)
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

-- Operational tables: full CRUD for runtime application role
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA registration TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA registration TO ${db_app_user};

-- Optional read-only service account (kule_app_ro)
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kule_app_ro') THEN
        GRANT USAGE ON SCHEMA registration TO kule_app_ro;
        GRANT SELECT ON ALL TABLES IN SCHEMA registration TO kule_app_ro;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA registration TO kule_app_ro;
    END IF;
END $$;
