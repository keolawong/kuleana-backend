-- V5: Sport-agnostic divisions, intake operation/event sync, privacy/location fields, and bracket audit log

ALTER TABLE tournament.tournaments
    ADD COLUMN IF NOT EXISTS operation_id UUID,
    ADD COLUMN IF NOT EXISTS source_form_id UUID,
    ADD COLUMN IF NOT EXISTS event_timezone VARCHAR(100) NOT NULL DEFAULT 'America/Denver',
    ADD COLUMN IF NOT EXISTS age_cutoff_strategy VARCHAR(32) NOT NULL DEFAULT 'EVENT_START_DATE',
    ADD COLUMN IF NOT EXISTS age_cutoff_date DATE;

CREATE INDEX IF NOT EXISTS idx_tournaments_operation_id
    ON tournament.tournaments (operation_id);

CREATE INDEX IF NOT EXISTS idx_tournaments_source_form_id
    ON tournament.tournaments (source_form_id);

ALTER TABLE tournament.modules
    ADD COLUMN IF NOT EXISTS source_form_id UUID,
    ADD COLUMN IF NOT EXISTS source_intake_job_id VARCHAR(255),
    ADD COLUMN IF NOT EXISTS intake_rank_config_json JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE INDEX IF NOT EXISTS idx_modules_source_intake_job
    ON tournament.modules (tournament_id, source_intake_job_id);

ALTER TABLE tournament.divisions
    ALTER COLUMN rank_group_id DROP NOT NULL,
    ALTER COLUMN gender_item_id DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS criteria_json JSONB NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE tournament.divisions
    DROP CONSTRAINT IF EXISTS divisions_rank_group_id_fkey,
    DROP CONSTRAINT IF EXISTS divisions_gender_item_id_fkey;

ALTER TABLE tournament.divisions
    ADD CONSTRAINT fk_divisions_rank_group
        FOREIGN KEY (rank_group_id) REFERENCES tournament.rank_groups(id) ON DELETE SET NULL,
    ADD CONSTRAINT fk_divisions_gender_item
        FOREIGN KEY (gender_item_id) REFERENCES tournament.collection_items(id) ON DELETE SET NULL;

ALTER TABLE tournament.schools
    ADD COLUMN IF NOT EXISTS state VARCHAR(64);

ALTER TABLE tournament.persons
    ADD COLUMN IF NOT EXISTS city VARCHAR(100),
    ADD COLUMN IF NOT EXISTS state VARCHAR(64),
    ADD COLUMN IF NOT EXISTS custom_attributes_json JSONB NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE tournament.competitor_entries
    ADD COLUMN IF NOT EXISTS city VARCHAR(100),
    ADD COLUMN IF NOT EXISTS state VARCHAR(64);

ALTER TABLE tournament.division_runs
    ADD COLUMN IF NOT EXISTS is_customized BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS customized_at_utc TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS customized_by UUID,
    ADD COLUMN IF NOT EXISTS reseed_notice_json JSONB;

CREATE TABLE IF NOT EXISTS tournament.bracket_audit_log (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    division_run_id UUID NOT NULL REFERENCES tournament.division_runs(id) ON DELETE CASCADE,
    action_type VARCHAR(48) NOT NULL,
    actor_user_id UUID,
    source_submission_id UUID,
    was_customized BOOLEAN NOT NULL DEFAULT FALSE,
    before_snapshot_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    after_snapshot_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    reason TEXT,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_bracket_audit_log_division_run
    ON tournament.bracket_audit_log (division_run_id, created_at_utc DESC);

CREATE INDEX IF NOT EXISTS idx_bracket_audit_log_tournament
    ON tournament.bracket_audit_log (tournament_id);

CREATE INDEX IF NOT EXISTS idx_bracket_audit_log_org
    ON tournament.bracket_audit_log (org_id);

ALTER TABLE tournament.pending_roster_changes
    ADD COLUMN IF NOT EXISTS module_id UUID REFERENCES tournament.modules(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS person_id UUID REFERENCES tournament.persons(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS resolution_notes TEXT,
    ADD COLUMN IF NOT EXISTS resolved_at_utc TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS resolved_by UUID;

CREATE INDEX IF NOT EXISTS idx_pending_roster_changes_module_id
    ON tournament.pending_roster_changes (module_id);

CREATE INDEX IF NOT EXISTS idx_pending_roster_changes_person_id
    ON tournament.pending_roster_changes (person_id);

GRANT USAGE ON SCHEMA tournament TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tournament TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA tournament TO ${db_app_user};
