-- V15: Add registration_tracking_events table for intake builder/public wizard/staff review activity tracking

CREATE TABLE IF NOT EXISTS registration.registration_tracking_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    form_id UUID REFERENCES registration.registration_forms(id) ON DELETE CASCADE,
    form_version_id UUID REFERENCES registration.registration_form_versions(id) ON DELETE SET NULL,
    submission_id UUID REFERENCES registration.registration_submissions(id) ON DELETE SET NULL,
    session_id VARCHAR(128),
    category VARCHAR(32) NOT NULL,
    source VARCHAR(16) NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    step_id VARCHAR(64),
    entity_type VARCHAR(64),
    entity_id VARCHAR(128),
    actor_user_id VARCHAR(255),
    actor_role VARCHAR(64),
    duration_ms INTEGER,
    status VARCHAR(32) NOT NULL DEFAULT 'SUCCESS',
    error_code VARCHAR(64),
    before_json JSONB,
    after_json JSONB,
    metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    client_timestamp_utc TIMESTAMPTZ,
    occurred_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_tracking_events_org_form_time
    ON registration.registration_tracking_events (org_id, form_id, occurred_at_utc DESC);

CREATE INDEX IF NOT EXISTS idx_tracking_events_form_type_time
    ON registration.registration_tracking_events (form_id, event_type, occurred_at_utc DESC);

CREATE INDEX IF NOT EXISTS idx_tracking_events_submission_time
    ON registration.registration_tracking_events (submission_id, occurred_at_utc DESC);

CREATE INDEX IF NOT EXISTS idx_tracking_events_session_time
    ON registration.registration_tracking_events (session_id, occurred_at_utc ASC);

CREATE INDEX IF NOT EXISTS idx_tracking_events_actor_time
    ON registration.registration_tracking_events (org_id, actor_user_id, occurred_at_utc DESC);

GRANT USAGE ON SCHEMA registration TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA registration TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA registration TO ${db_app_user};
