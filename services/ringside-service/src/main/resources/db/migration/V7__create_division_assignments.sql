-- V7: Persistent division assignments for 2-stage bracketing workflow (auto-assign, manual override, unmatched & conflict queue)

CREATE TABLE IF NOT EXISTS tournament.division_assignments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    module_id UUID NOT NULL REFERENCES tournament.modules(id) ON DELETE CASCADE,
    person_id UUID NOT NULL REFERENCES tournament.persons(id) ON DELETE CASCADE,
    division_id UUID REFERENCES tournament.divisions(id) ON DELETE SET NULL,
    status VARCHAR(32) NOT NULL,
    candidate_division_ids_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    missing_fields_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    reason TEXT,
    assigned_by UUID,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_division_assignments_org_tourn_mod_person
        UNIQUE (org_id, tournament_id, module_id, person_id),
    CONSTRAINT chk_division_assignments_status
        CHECK (status IN ('ASSIGNED', 'MANUAL_OVERRIDE', 'UNMATCHED', 'CONFLICT'))
);

CREATE INDEX IF NOT EXISTS idx_division_assignments_org_tourn_status
    ON tournament.division_assignments (org_id, tournament_id, status);

CREATE INDEX IF NOT EXISTS idx_division_assignments_org_tourn_div
    ON tournament.division_assignments (org_id, tournament_id, division_id);

CREATE INDEX IF NOT EXISTS idx_division_assignments_org_person
    ON tournament.division_assignments (org_id, person_id);

CREATE INDEX IF NOT EXISTS idx_division_assignments_module_id
    ON tournament.division_assignments (module_id);

GRANT USAGE ON SCHEMA tournament TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tournament TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA tournament TO ${db_app_user};
