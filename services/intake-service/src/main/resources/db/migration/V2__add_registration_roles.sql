-- V2: Add event-scoped registration roles, user role assignments, role links, and role visibility/audit columns

CREATE TABLE IF NOT EXISTS registration.registration_roles (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    external_event_id VARCHAR(255) NOT NULL,
    code VARCHAR(64) NOT NULL,
    label VARCHAR(255) NOT NULL,
    description TEXT,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_registration_roles_org_event_code UNIQUE (org_id, external_event_id, code)
);

CREATE INDEX IF NOT EXISTS idx_registration_roles_org_event
    ON registration.registration_roles (org_id, external_event_id);

CREATE TABLE IF NOT EXISTS registration.registration_user_roles (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    external_event_id VARCHAR(255) NOT NULL,
    account_user_id VARCHAR(255) NOT NULL,
    role_id UUID NOT NULL REFERENCES registration.registration_roles(id) ON DELETE CASCADE,
    assigned_by_user_id VARCHAR(255),
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_registration_user_roles_account_role UNIQUE (account_user_id, role_id)
);

CREATE INDEX IF NOT EXISTS idx_registration_user_roles_org_event_user
    ON registration.registration_user_roles (org_id, external_event_id, account_user_id);

CREATE TABLE IF NOT EXISTS registration.registration_role_links (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    form_id UUID NOT NULL REFERENCES registration.registration_forms(id) ON DELETE CASCADE,
    link_code VARCHAR(64) NOT NULL,
    label VARCHAR(255) NOT NULL,
    role_ids_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_registration_role_links_form_code UNIQUE (form_id, link_code)
);

CREATE INDEX IF NOT EXISTS idx_registration_role_links_form_active
    ON registration.registration_role_links (form_id, is_active);

ALTER TABLE registration.registration_options
    ADD COLUMN IF NOT EXISTS visible_to_roles_json JSONB NOT NULL DEFAULT '[]'::jsonb;

ALTER TABLE registration.registration_submissions
    ADD COLUMN IF NOT EXISTS active_roles_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS applied_link_code VARCHAR(64);
