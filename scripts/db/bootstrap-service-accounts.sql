-- bootstrap-service-accounts.sql
-- Idempotent PostgreSQL service-account bootstrap script for Neon (Dev, Test, Prod).
-- Run ONCE per environment as the database owner (neondb_owner).
--
-- Creates least-privilege runtime accounts:
--   1. kule_app_rw          — Runtime Read-Write API service account (WORM-enforced on immutable audit tables)
--   2. kule_app_ro          — Read-Only analytics, reporting, and support service account
--   3. tracker_audit_sealer — Dedicated tracker hash-chain sealer role (created NOLOGIN; DBA enables LOGIN + password)
--
-- Usage (psql):
--   psql "postgresql://neondb_owner:<OWNER_PW>@<NEON_HOST>/neondb?sslmode=require" \
--     -v rw_password="<STRONG_RW_PASSWORD>" \
--     -v ro_password="<STRONG_RO_PASSWORD>" \
--     -f scripts/db/bootstrap-service-accounts.sql

\set ON_ERROR_STOP on

-- Pass psql variables safely into session GUCs for PL/pgSQL validation & parameterized DDL
SELECT set_config('kule.rw_password', :'rw_password', false);
SELECT set_config('kule.ro_password', :'ro_password', false);

-- ============================================================================
-- 1. Create or Update Service Account Roles (Idempotent)
-- ============================================================================
DO $$
DECLARE
    v_rw_pw TEXT := current_setting('kule.rw_password', true);
    v_ro_pw TEXT := current_setting('kule.ro_password', true);
BEGIN
    IF v_rw_pw IS NULL OR trim(v_rw_pw) = '' OR v_rw_pw LIKE '<%>' THEN
        RAISE EXCEPTION 'Provide a strong non-empty password via -v rw_password=...';
    END IF;

    IF v_ro_pw IS NULL OR trim(v_ro_pw) = '' OR v_ro_pw LIKE '<%>' THEN
        RAISE EXCEPTION 'Provide a strong non-empty password via -v ro_password=...';
    END IF;

    -- Read-Write Runtime Service Account
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kule_app_rw') THEN
        EXECUTE format(
            'CREATE ROLE kule_app_rw LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION PASSWORD %L',
            v_rw_pw
        );
        RAISE NOTICE 'Created role kule_app_rw';
    ELSE
        EXECUTE format('ALTER ROLE kule_app_rw WITH LOGIN PASSWORD %L', v_rw_pw);
        RAISE NOTICE 'Updated password for existing role kule_app_rw';
    END IF;

    -- Read-Only Service Account
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kule_app_ro') THEN
        EXECUTE format(
            'CREATE ROLE kule_app_ro LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION PASSWORD %L',
            v_ro_pw
        );
        RAISE NOTICE 'Created role kule_app_ro';
    ELSE
        EXECUTE format('ALTER ROLE kule_app_ro WITH LOGIN PASSWORD %L', v_ro_pw);
        RAISE NOTICE 'Updated password for existing role kule_app_ro';
    END IF;

    -- Dedicated Tracker Audit Sealer Role (NOLOGIN by default; DBA sets password & LOGIN before prod deploy)
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tracker_audit_sealer') THEN
        CREATE ROLE tracker_audit_sealer NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION;
        RAISE NOTICE 'Created role tracker_audit_sealer (NOLOGIN; run ALTER ROLE tracker_audit_sealer WITH LOGIN PASSWORD ... to activate)';
    ELSE
        RAISE NOTICE 'Role tracker_audit_sealer already exists';
    END IF;
END $$;

-- Clear temporary session GUCs
RESET kule.rw_password;
RESET kule.ro_password;

-- ============================================================================
-- 2. Ensure All Service Schemas Exist & Restrict Public Schema Creation
-- ============================================================================
CREATE SCHEMA IF NOT EXISTS auth;
CREATE SCHEMA IF NOT EXISTS tracker;
CREATE SCHEMA IF NOT EXISTS asset;
CREATE SCHEMA IF NOT EXISTS registration;
CREATE SCHEMA IF NOT EXISTS tournament;

REVOKE CREATE ON SCHEMA public FROM PUBLIC;

-- ============================================================================
-- 3. Grant Schema, Table, Sequence, and Default Privileges
--    Applies to auth, tracker, and any future schemas (asset, registration, tournament) if present.
-- ============================================================================
DO $$
DECLARE
    v_schema TEXT;
    v_owner  TEXT := current_user;
    v_tbl    RECORD;
BEGIN
    FOREACH v_schema IN ARRAY ARRAY['auth', 'tracker', 'asset', 'registration', 'tournament'] LOOP
        IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = v_schema) THEN
            -- Database CONNECT
            EXECUTE format('GRANT CONNECT ON DATABASE %I TO kule_app_rw, kule_app_ro', current_database());

            -- Schema USAGE (never CREATE for runtime roles)
            EXECUTE format('GRANT USAGE ON SCHEMA %I TO kule_app_rw, kule_app_ro', v_schema);

            -- kule_app_rw: CRUD on existing tables & sequences
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO kule_app_rw', v_schema);
            EXECUTE format('GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA %I TO kule_app_rw', v_schema);

            -- kule_app_ro: SELECT-only on existing tables/views & sequences
            EXECUTE format('GRANT SELECT ON ALL TABLES IN SCHEMA %I TO kule_app_ro', v_schema);
            EXECUTE format('GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA %I TO kule_app_ro', v_schema);

            -- Default privileges for future tables/sequences created by the migration owner (neondb_owner)
            EXECUTE format(
                'ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO kule_app_rw',
                v_owner, v_schema
            );
            EXECUTE format(
                'ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA %I GRANT USAGE, SELECT ON SEQUENCES TO kule_app_rw',
                v_owner, v_schema
            );
            EXECUTE format(
                'ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA %I GRANT SELECT ON TABLES TO kule_app_ro',
                v_owner, v_schema
            );
            EXECUTE format(
                'ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA %I GRANT USAGE, SELECT ON SEQUENCES TO kule_app_ro',
                v_owner, v_schema
            );
        END IF;
    END LOOP;

    -- ========================================================================
    -- 4. Enforce WORM (Append-Only) Restrictions on Immutable Audit Tables
    --    (Also re-enforced on every Flyway run by R__grant_role_permissions.sql)
    -- ========================================================================
    IF to_regclass('auth.access_audit_log') IS NOT NULL THEN
        REVOKE UPDATE, DELETE, TRUNCATE ON auth.access_audit_log FROM kule_app_rw;
        GRANT SELECT, INSERT ON auth.access_audit_log TO kule_app_rw;
    END IF;

    -- Tracker strictly append-only tables & partitions
    FOR v_tbl IN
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
        EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE ON tracker.%I FROM kule_app_rw', v_tbl.relname);
        EXECUTE format('GRANT SELECT, INSERT ON tracker.%I TO kule_app_rw', v_tbl.relname);
    END LOOP;

    -- Tracker soft-state evidence tables (no DELETE/TRUNCATE)
    FOREACH v_schema IN ARRAY ARRAY['approval_request', 'control_finding', 'control_definition'] LOOP
        IF to_regclass('tracker.' || v_schema) IS NOT NULL THEN
            EXECUTE format('REVOKE DELETE, TRUNCATE ON tracker.%I FROM kule_app_rw', v_schema);
        END IF;
    END LOOP;

    -- Dedicated tracker_audit_sealer grants (exclusive sealing UPDATE + checkpoint INSERT)
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tracker_audit_sealer')
       AND EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = 'tracker') THEN
        GRANT USAGE ON SCHEMA tracker TO tracker_audit_sealer;

        FOR v_tbl IN
            SELECT c.relname
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = 'tracker'
              AND c.relkind IN ('r', 'p')
              AND (c.relname = 'audit_event' OR c.relname LIKE 'audit_event_%')
        LOOP
            EXECUTE format('REVOKE ALL ON tracker.%I FROM tracker_audit_sealer', v_tbl.relname);
            EXECUTE format('GRANT SELECT ON tracker.%I TO tracker_audit_sealer', v_tbl.relname);
            EXECUTE format('GRANT UPDATE (seq, prev_hash, hash, sealed_at) ON tracker.%I TO tracker_audit_sealer', v_tbl.relname);
        END LOOP;

        IF to_regclass('tracker.audit_checkpoint') IS NOT NULL THEN
            REVOKE ALL ON tracker.audit_checkpoint FROM tracker_audit_sealer;
            GRANT SELECT, INSERT ON tracker.audit_checkpoint TO tracker_audit_sealer;
        END IF;
    END IF;
END $$;

-- Verification summary
SELECT rolname, rolcanlogin, rolsuper, rolcreatedb, rolcreaterole
FROM pg_roles
WHERE rolname IN ('kule_app_rw', 'kule_app_ro', 'tracker_audit_sealer')
ORDER BY rolname;
