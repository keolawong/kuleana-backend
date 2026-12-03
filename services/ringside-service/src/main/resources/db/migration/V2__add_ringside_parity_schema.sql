-- V2: Ringside feature parity schema for tournament-service (multi-tenant org_id scoped)

ALTER TABLE tournament.tournaments
    ADD COLUMN IF NOT EXISTS description TEXT,
    ADD COLUMN IF NOT EXISTS location VARCHAR(255),
    ADD COLUMN IF NOT EXISTS default_match_duration_in_minutes INT NOT NULL DEFAULT 4;

ALTER TABLE tournament.rings
    ADD COLUMN IF NOT EXISTS display_name VARCHAR(255),
    ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE tournament.collections (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    tournament_id UUID REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    description TEXT,
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_collections_org_id ON tournament.collections (org_id);
CREATE INDEX idx_collections_tournament_id ON tournament.collections (tournament_id);

CREATE TABLE tournament.collection_items (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    collection_id UUID NOT NULL REFERENCES tournament.collections(id) ON DELETE CASCADE,
    display_text VARCHAR(255) NOT NULL,
    value_text VARCHAR(255) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    display_order INT NOT NULL DEFAULT 0,
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_collection_items_org_id ON tournament.collection_items (org_id);
CREATE INDEX idx_collection_items_collection_id ON tournament.collection_items (collection_id);

CREATE TABLE tournament.ranks (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    display_text VARCHAR(255) NOT NULL,
    value_text VARCHAR(255) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    display_order INT NOT NULL DEFAULT 0,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ranks_org_id ON tournament.ranks (org_id);

CREATE TABLE tournament.rank_groups (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    description TEXT,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_rank_groups_org_id ON tournament.rank_groups (org_id);
CREATE INDEX idx_rank_groups_tournament_id ON tournament.rank_groups (tournament_id);

CREATE TABLE tournament.rank_group_ranks (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    rank_group_id UUID NOT NULL REFERENCES tournament.rank_groups(id) ON DELETE CASCADE,
    rank_id UUID NOT NULL REFERENCES tournament.ranks(id) ON DELETE CASCADE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_rank_group_ranks_pair UNIQUE (rank_group_id, rank_id)
);

CREATE INDEX idx_rank_group_ranks_org_id ON tournament.rank_group_ranks (org_id);

CREATE TABLE tournament.schools (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255),
    abbreviation VARCHAR(50),
    contact_name VARCHAR(255),
    contact_email VARCHAR(255),
    city VARCHAR(100),
    state_item_id UUID REFERENCES tournament.collection_items(id) ON DELETE SET NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_schools_org_id ON tournament.schools (org_id);

CREATE TABLE tournament.persons (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    source_submission_id UUID,
    school_id UUID REFERENCES tournament.schools(id) ON DELETE SET NULL,
    rank_id UUID REFERENCES tournament.ranks(id) ON DELETE SET NULL,
    gender_item_id UUID REFERENCES tournament.collection_items(id) ON DELETE SET NULL,
    first_name VARCHAR(255) NOT NULL,
    last_name VARCHAR(255) NOT NULL,
    email VARCHAR(255),
    date_of_birth DATE,
    weight DOUBLE PRECISION,
    height DOUBLE PRECISION,
    membership_id VARCHAR(255),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    info_changed_ack_at_utc TIMESTAMPTZ,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_persons_org_id ON tournament.persons (org_id);
CREATE INDEX idx_persons_source_submission_id ON tournament.persons (source_submission_id);
CREATE INDEX idx_persons_school_id ON tournament.persons (school_id);

CREATE TABLE tournament.roles (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    name VARCHAR(100) NOT NULL,
    display_name VARCHAR(100),
    description TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_tournament_roles_org_name UNIQUE (org_id, name)
);

CREATE INDEX idx_tournament_roles_org_id ON tournament.roles (org_id);

CREATE TABLE tournament.person_roles (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    person_id UUID NOT NULL REFERENCES tournament.persons(id) ON DELETE CASCADE,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    role_id UUID NOT NULL REFERENCES tournament.roles(id) ON DELETE CASCADE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_person_roles_tuple UNIQUE (person_id, tournament_id, role_id)
);

CREATE INDEX idx_person_roles_org_id ON tournament.person_roles (org_id);
CREATE INDEX idx_person_roles_tournament_id ON tournament.person_roles (tournament_id);

CREATE TABLE tournament.modules (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    tournament_id UUID NOT NULL REFERENCES tournament.tournaments(id) ON DELETE CASCADE,
    event_config_id UUID REFERENCES tournament.event_configs(id) ON DELETE SET NULL,
    collection_item_id UUID REFERENCES tournament.collection_items(id) ON DELETE SET NULL,
    name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255),
    bracket_type VARCHAR(50) NOT NULL DEFAULT 'SINGLE_ELIMINATION',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_modules_org_id ON tournament.modules (org_id);
CREATE INDEX idx_modules_tournament_id ON tournament.modules (tournament_id);

CREATE TABLE tournament.module_competitors (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    module_id UUID NOT NULL REFERENCES tournament.modules(id) ON DELETE CASCADE,
    person_id UUID NOT NULL REFERENCES tournament.persons(id) ON DELETE CASCADE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_module_competitors_pair UNIQUE (module_id, person_id)
);

CREATE INDEX idx_module_competitors_org_id ON tournament.module_competitors (org_id);
CREATE INDEX idx_module_competitors_module_id ON tournament.module_competitors (module_id);

CREATE TABLE tournament.divisions (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    module_id UUID NOT NULL REFERENCES tournament.modules(id) ON DELETE CASCADE,
    rank_group_id UUID NOT NULL REFERENCES tournament.rank_groups(id) ON DELETE RESTRICT,
    gender_item_id UUID NOT NULL REFERENCES tournament.collection_items(id) ON DELETE RESTRICT,
    name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255),
    min_age INT,
    max_age INT,
    min_height NUMERIC(5,2),
    max_height NUMERIC(5,2),
    min_weight NUMERIC(5,2),
    max_weight NUMERIC(5,2),
    pss INT,
    hogu INT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_divisions_org_id ON tournament.divisions (org_id);
CREATE INDEX idx_divisions_module_id ON tournament.divisions (module_id);

ALTER TABLE tournament.division_runs
    ALTER COLUMN event_config_id DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS division_id UUID REFERENCES tournament.divisions(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS display_name VARCHAR(255),
    ADD COLUMN IF NOT EXISTS bracket_type VARCHAR(50) NOT NULL DEFAULT 'SINGLE_ELIMINATION',
    ADD COLUMN IF NOT EXISTS is_exhibition BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX idx_division_runs_division_id ON tournament.division_runs (division_id);

ALTER TABLE tournament.competitor_entries
    ADD COLUMN IF NOT EXISTS person_id UUID REFERENCES tournament.persons(id) ON DELETE SET NULL;

CREATE INDEX idx_competitor_entries_person_id ON tournament.competitor_entries (person_id);

ALTER TABLE tournament.matches_or_heats
    ADD COLUMN IF NOT EXISTS parent_match_1_id UUID REFERENCES tournament.matches_or_heats(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS parent_match_2_id UUID REFERENCES tournament.matches_or_heats(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS competitor_1_person_id UUID REFERENCES tournament.persons(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS competitor_2_person_id UUID REFERENCES tournament.persons(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS winner_person_id UUID REFERENCES tournament.persons(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS match_order INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS match_identifier VARCHAR(50);

CREATE TABLE tournament.bracket_results (
    id UUID PRIMARY KEY,
    org_id UUID NOT NULL,
    division_run_id UUID NOT NULL REFERENCES tournament.division_runs(id) ON DELETE CASCADE,
    person_id UUID NOT NULL REFERENCES tournament.persons(id) ON DELETE CASCADE,
    placement INT NOT NULL,
    recorded_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_bracket_results_pair UNIQUE (division_run_id, person_id)
);

CREATE INDEX idx_bracket_results_org_id ON tournament.bracket_results (org_id);
CREATE INDEX idx_bracket_results_division_run_id ON tournament.bracket_results (division_run_id);
