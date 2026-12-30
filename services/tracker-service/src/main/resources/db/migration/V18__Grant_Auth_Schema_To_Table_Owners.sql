-- V18: Grant USAGE on auth schema to table owners so foreign key triggers can execute
-- Idempotent guard: only grants to legacy named roles when those roles exist.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kahua_migration_test') THEN
        GRANT USAGE, CREATE ON SCHEMA auth TO kahua_migration_test;
        GRANT ALL ON ALL TABLES IN SCHEMA auth TO kahua_migration_test;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA auth TO kahua_migration_test;
    END IF;

    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kahua_tracker_rwt') THEN
        GRANT USAGE ON SCHEMA auth TO kahua_tracker_rwt;
    END IF;
END $$;

GRANT USAGE ON SCHEMA auth TO PUBLIC;

-- Ensure all current and future tables in auth schema are accessible to runtime user
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA auth TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA auth TO ${db_app_user};
