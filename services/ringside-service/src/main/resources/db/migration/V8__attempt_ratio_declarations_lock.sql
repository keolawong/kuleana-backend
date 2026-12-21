-- V7: ATTEMPT_RATIO pre-break declarations lock on division_runs

ALTER TABLE tournament.division_runs
    ADD COLUMN IF NOT EXISTS declarations_locked BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS declarations_locked_at_utc TIMESTAMPTZ;

GRANT USAGE ON SCHEMA tournament TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tournament TO ${db_app_user};
