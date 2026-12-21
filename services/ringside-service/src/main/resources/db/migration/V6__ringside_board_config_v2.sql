-- V6: Ringside Board Configuration v2 (Event/Division rule overrides, audit reason code, and match metadata support)

ALTER TABLE tournament.divisions
    ADD COLUMN IF NOT EXISTS rule_overrides_json JSONB;

ALTER TABLE tournament.division_runs
    ADD COLUMN IF NOT EXISTS rule_overrides_json JSONB,
    ADD COLUMN IF NOT EXISTS locked_rules_json JSONB,
    ADD COLUMN IF NOT EXISTS rules_locked_at_utc TIMESTAMPTZ;

ALTER TABLE tournament.matches_or_heats
    ADD COLUMN IF NOT EXISTS bracket_section VARCHAR(32);

ALTER TABLE tournament.bracket_audit_log
    ADD COLUMN IF NOT EXISTS reason_code VARCHAR(64);

GRANT USAGE ON SCHEMA tournament TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tournament TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA tournament TO ${db_app_user};
