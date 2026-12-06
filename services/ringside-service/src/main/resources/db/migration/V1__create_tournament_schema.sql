CREATE SCHEMA IF NOT EXISTS tournament;

CREATE SEQUENCE IF NOT EXISTS tournament.score_event_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE tournament.tournaments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    name VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
    write_lease_holder VARCHAR(128),
    starts_at_utc TIMESTAMPTZ,
    ends_at_utc TIMESTAMPTZ,
    settings_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_tournaments_org_id ON tournament.tournaments (org_id);

CREATE TABLE tournament.event_configs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(255) NOT NULL,
    scoring_engine_type VARCHAR(48) NOT NULL,
    scoreboard_template VARCHAR(48) NOT NULL,
    rules_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_event_configs_org_code UNIQUE (org_id, code)
);

CREATE INDEX idx_event_configs_org_id ON tournament.event_configs (org_id);

CREATE TABLE tournament.rings (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    name VARCHAR(128) NOT NULL,
    display_order INT NOT NULL DEFAULT 0,
    active_division_run_id UUID,
    assigned_operator_id UUID,
    assigned_operator_name VARCHAR(128),
    status VARCHAR(32) NOT NULL DEFAULT 'IDLE',
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_rings_tournament_id ON tournament.rings (tournament_id);
CREATE INDEX idx_rings_org_id ON tournament.rings (org_id);

CREATE TABLE tournament.division_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    ring_id UUID REFERENCES tournament.rings(id) ON DELETE SET NULL,
    event_config_id UUID NOT NULL REFERENCES tournament.event_configs(id),
    source_form_id UUID,
    source_option_id UUID,
    name VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'QUEUED',
    sequence_order INT NOT NULL DEFAULT 0,
    rules_locked_at_utc TIMESTAMPTZ,
    locked_rules_json JSONB,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_division_runs_tournament_id ON tournament.division_runs (tournament_id);
CREATE INDEX idx_division_runs_ring_id ON tournament.division_runs (ring_id);
CREATE INDEX idx_division_runs_org_id ON tournament.division_runs (org_id);

CREATE TABLE tournament.competitor_entries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    division_run_id UUID NOT NULL REFERENCES tournament.division_runs(id) ON DELETE CASCADE,
    source_submission_id UUID,
    competitor_number INT,
    display_name VARCHAR(255) NOT NULL,
    public_display_name VARCHAR(255) NOT NULL,
    club_or_team VARCHAR(255),
    seed INT NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL DEFAULT 'CHECKED_IN',
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_competitor_entries_division_run_id ON tournament.competitor_entries (division_run_id);
CREATE INDEX idx_competitor_entries_source_submission_id ON tournament.competitor_entries (source_submission_id);

CREATE TABLE tournament.matches_or_heats (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    division_run_id UUID NOT NULL REFERENCES tournament.division_runs(id) ON DELETE CASCADE,
    round_number INT NOT NULL DEFAULT 1,
    position_in_round INT NOT NULL DEFAULT 1,
    next_match_id UUID,
    loser_next_match_id UUID,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    participants_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    clock_state_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    state_version BIGINT NOT NULL DEFAULT 0,
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_matches_division_run_id ON tournament.matches_or_heats (division_run_id);

CREATE TABLE tournament.score_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    ring_id UUID REFERENCES tournament.rings(id) ON DELETE SET NULL,
    match_id UUID REFERENCES tournament.matches_or_heats(id) ON DELETE SET NULL,
    seq_no BIGINT NOT NULL,
    event_type VARCHAR(48) NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    reason_code VARCHAR(64),
    idempotency_key UUID NOT NULL,
    actor_user_id UUID,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    cloud_synced_at_utc TIMESTAMPTZ,
    CONSTRAINT uq_score_events_idempotency UNIQUE (idempotency_key)
);

CREATE INDEX idx_score_events_tournament_seq ON tournament.score_events (tournament_id, seq_no);
CREATE INDEX idx_score_events_cloud_sync ON tournament.score_events (cloud_synced_at_utc) WHERE cloud_synced_at_utc IS NULL;

CREATE TABLE tournament.pending_roster_changes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    division_run_id UUID REFERENCES tournament.division_runs(id) ON DELETE CASCADE,
    source_submission_id UUID NOT NULL,
    change_type VARCHAR(48) NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_pending_roster_changes_tournament_id ON tournament.pending_roster_changes (tournament_id);
