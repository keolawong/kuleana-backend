-- V15: Decouple Authentication & IAM from Tracker schema into dedicated Auth schema
-- Idempotent guard: skips moves/views when auth-service V6+ already owns the auth schema.

-- 1. Create auth schema and grant access
CREATE SCHEMA IF NOT EXISTS auth;
GRANT USAGE ON SCHEMA auth TO ${db_app_user};

-- 2. Move user & IAM tables from tracker schema to auth schema (only if not already present in auth)
DO $$
DECLARE
    v_tbl TEXT;
BEGIN
    FOREACH v_tbl IN ARRAY ARRAY[
        'users', 'roles', 'user_roles', 'pages', 'permissions',
        'role_pages', 'role_permissions', 'user_security_questions'
    ] LOOP
        IF to_regclass('tracker.' || v_tbl) IS NOT NULL
           AND to_regclass('auth.' || v_tbl) IS NULL THEN
            EXECUTE format('ALTER TABLE tracker.%I SET SCHEMA auth', v_tbl);
        END IF;
    END LOOP;
END $$;

-- 3. Grant full DML permissions on auth tables to application user
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA auth TO ${db_app_user};
ALTER DEFAULT PRIVILEGES IN SCHEMA auth GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ${db_app_user};

-- 4. Create transparent, auto-updatable views in tracker schema only where legacy auth tables exist
--    (skipped when auth-service V6+ has replaced legacy roles/pages/permissions tables)
DO $$
DECLARE
    v_tbl TEXT;
BEGIN
    FOREACH v_tbl IN ARRAY ARRAY[
        'users', 'roles', 'user_roles', 'pages', 'permissions',
        'role_pages', 'role_permissions', 'user_security_questions'
    ] LOOP
        IF to_regclass('auth.' || v_tbl) IS NOT NULL
           AND (to_regclass('tracker.' || v_tbl) IS NULL
                OR EXISTS (
                    SELECT 1 FROM pg_class c
                    JOIN pg_namespace n ON n.oid = c.relnamespace
                    WHERE n.nspname = 'tracker' AND c.relname = v_tbl AND c.relkind = 'v'
                )) THEN
            EXECUTE format('CREATE OR REPLACE VIEW tracker.%I AS SELECT * FROM auth.%I', v_tbl, v_tbl);
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.%I TO %I', v_tbl, '${db_app_user}');
        END IF;
    END LOOP;
END $$;
