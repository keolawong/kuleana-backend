-- V6__unified_access_groups_iam.sql
-- Clean-slate Unified Access Groups IAM model (Option 2: Kuleana-Native Access Groups, Entra-Ready).
-- Safe on both fresh PostgreSQL databases (after V1-V5) and existing dev/staging databases.
-- Zero hardcoded primary key UUIDs; all seed bindings use CTEs.

SET search_path TO auth, public;

-- ============================================================================
-- 1. Drop Legacy Unscoped RBAC Tables (CASCADE clears legacy tracker.* views)
-- ============================================================================
DROP TABLE IF EXISTS auth.role_pages CASCADE;
DROP TABLE IF EXISTS auth.role_permissions CASCADE;
DROP TABLE IF EXISTS auth.permissions CASCADE;
DROP TABLE IF EXISTS auth.user_roles CASCADE;
DROP TABLE IF EXISTS auth.user_applications CASCADE;
DROP TABLE IF EXISTS auth.pages CASCADE;
DROP TABLE IF EXISTS auth.roles CASCADE;
DROP TABLE IF EXISTS auth.app_registration_configs CASCADE;
DROP TABLE IF EXISTS auth.user_organizations CASCADE;

-- ============================================================================
-- 2. Evolve auth.organizations (Canonical Org IDs across all sub-apps)
-- ============================================================================
ALTER TABLE auth.organizations
    ALTER COLUMN slug TYPE VARCHAR(100),
    ALTER COLUMN name TYPE VARCHAR(200);

-- Normalize existing lowercase status values prior to CHECK constraint
UPDATE auth.organizations
SET status = CASE
    WHEN UPPER(TRIM(status)) = 'SUSPENDED' THEN 'SUSPENDED'
    ELSE 'ACTIVE'
END;

ALTER TABLE auth.organizations
    ALTER COLUMN status TYPE VARCHAR(20),
    ALTER COLUMN status SET DEFAULT 'ACTIVE';

ALTER TABLE auth.organizations
    DROP CONSTRAINT IF EXISTS chk_organizations_status;

ALTER TABLE auth.organizations
    ADD CONSTRAINT chk_organizations_status CHECK (status IN ('ACTIVE', 'SUSPENDED'));

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'auth'
          AND table_name = 'organizations'
          AND column_name = 'org_number'
    ) THEN
        ALTER TABLE auth.organizations
            ADD COLUMN org_number INT GENERATED ALWAYS AS IDENTITY;
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uq_organizations_org_number
    ON auth.organizations (org_number);

-- Seed canonical default-org and balloon-fiesta if not already present (no hardcoded PKs)
INSERT INTO auth.organizations (slug, name, description, status, is_default)
SELECT 'default-org', 'Default Organization', 'Default system organization', 'ACTIVE', true
WHERE NOT EXISTS (SELECT 1 FROM auth.organizations WHERE LOWER(slug) = 'default-org');

UPDATE auth.organizations
SET is_default = true
WHERE LOWER(slug) = 'default-org'
  AND NOT EXISTS (SELECT 1 FROM auth.organizations WHERE is_default = true);

INSERT INTO auth.organizations (slug, name, description, status, is_default)
SELECT 'balloon-fiesta', 'Albuquerque International Balloon Fiesta', 'Albuquerque International Balloon Fiesta organization', 'ACTIVE', false
WHERE NOT EXISTS (SELECT 1 FROM auth.organizations WHERE LOWER(slug) = 'balloon-fiesta');

-- ============================================================================
-- 3. Evolve auth.users (Instant Revocation, Entra External Subject, Status)
-- ============================================================================
ALTER TABLE auth.users
    ADD COLUMN IF NOT EXISTS tokens_valid_after TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    ADD COLUMN IF NOT EXISTS external_sub VARCHAR(255),
    ADD COLUMN IF NOT EXISTS display_name VARCHAR(200),
    ADD COLUMN IF NOT EXISTS status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE';

UPDATE auth.users
SET display_name = COALESCE(
    NULLIF(TRIM(CONCAT_WS(' ', first_name, last_name)), ''),
    username
)
WHERE display_name IS NULL OR TRIM(display_name) = '';

ALTER TABLE auth.users
    DROP CONSTRAINT IF EXISTS chk_users_status;

ALTER TABLE auth.users
    ADD CONSTRAINT chk_users_status CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DISABLED'));

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_external_sub
    ON auth.users (external_sub)
    WHERE external_sub IS NOT NULL;

-- ============================================================================
-- 4. Sub-App Registry & Per-Org Sub-App Enablement
-- ============================================================================
CREATE TABLE IF NOT EXISTS auth.sub_apps (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    code            VARCHAR(50) UNIQUE NOT NULL,
    display_name    VARCHAR(100) NOT NULL,
    base_path       VARCHAR(100) NOT NULL,
    is_released     BOOLEAN NOT NULL DEFAULT false,
    display_order   INT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now())
);

INSERT INTO auth.sub_apps (code, display_name, base_path, is_released, display_order)
VALUES
    ('access',   'Access Control', '/access',   true,  1),
    ('tracker',  'Tracker',        '/tracker',  true,  2),
    ('assets',   'Assets',         '/assets',   false, 3),
    ('intake',   'Intake',         '/intake',   false, 4),
    ('ringside', 'Ringside',       '/ringside', false, 5)
ON CONFLICT (code) DO UPDATE
SET display_name  = EXCLUDED.display_name,
    base_path     = EXCLUDED.base_path,
    is_released   = EXCLUDED.is_released,
    display_order = EXCLUDED.display_order,
    updated_at    = timezone('UTC', now());

CREATE TABLE IF NOT EXISTS auth.org_sub_apps (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id      UUID NOT NULL REFERENCES auth.organizations(id) ON DELETE CASCADE,
    sub_app_id  UUID NOT NULL REFERENCES auth.sub_apps(id) ON DELETE CASCADE,
    is_enabled  BOOLEAN NOT NULL DEFAULT true,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    CONSTRAINT uq_org_sub_apps UNIQUE (org_id, sub_app_id)
);

CREATE INDEX IF NOT EXISTS idx_org_sub_apps_org_enabled
    ON auth.org_sub_apps (org_id, is_enabled);

-- Enable released Wave 1 sub-apps (access + tracker) for all seeded organizations
INSERT INTO auth.org_sub_apps (org_id, sub_app_id, is_enabled)
SELECT o.id, sa.id, true
FROM auth.organizations o
CROSS JOIN auth.sub_apps sa
WHERE sa.code IN ('access', 'tracker')
ON CONFLICT (org_id, sub_app_id) DO NOTHING;

-- ============================================================================
-- 5. Kuleana-Native Access Groups (Entra-Ready)
-- ============================================================================
CREATE TABLE IF NOT EXISTS auth.access_groups (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id            UUID NULL REFERENCES auth.organizations(id) ON DELETE CASCADE,
    slug              VARCHAR(100) NOT NULL,
    display_name      VARCHAR(150) NOT NULL,
    description       TEXT,
    idp_provider      VARCHAR(32) NOT NULL DEFAULT 'LOCAL',
    external_group_id VARCHAR(255) NULL UNIQUE,
    is_active         BOOLEAN NOT NULL DEFAULT true,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    CONSTRAINT chk_access_groups_idp CHECK (idp_provider IN ('LOCAL', 'ENTRA_ID'))
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_access_groups_org_slug
    ON auth.access_groups (org_id, LOWER(slug))
    WHERE org_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_access_groups_global_slug
    ON auth.access_groups (LOWER(slug))
    WHERE org_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_access_groups_org_active
    ON auth.access_groups (org_id, is_active);

-- User -> Access Group memberships
CREATE TABLE IF NOT EXISTS auth.user_access_groups (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    group_id    UUID NOT NULL REFERENCES auth.access_groups(id) ON DELETE CASCADE,
    assigned_by UUID NULL REFERENCES auth.users(id) ON DELETE SET NULL,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    CONSTRAINT uq_user_access_groups UNIQUE (user_id, group_id)
);

CREATE INDEX IF NOT EXISTS idx_user_access_groups_user
    ON auth.user_access_groups (user_id);

CREATE INDEX IF NOT EXISTS idx_user_access_groups_group
    ON auth.user_access_groups (group_id);

-- Access Group -> Org + Sub-App access tier
CREATE TABLE IF NOT EXISTS auth.group_app_access (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    group_id    UUID NOT NULL REFERENCES auth.access_groups(id) ON DELETE CASCADE,
    org_id      UUID NOT NULL REFERENCES auth.organizations(id) ON DELETE CASCADE,
    sub_app_id  UUID NOT NULL REFERENCES auth.sub_apps(id) ON DELETE CASCADE,
    base_tier   VARCHAR(32) NOT NULL,
    is_active   BOOLEAN NOT NULL DEFAULT true,
    created_by  UUID NULL REFERENCES auth.users(id) ON DELETE SET NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    CONSTRAINT uq_group_app_access UNIQUE (group_id, org_id, sub_app_id),
    CONSTRAINT chk_group_app_access_tier CHECK (
        base_tier IN ('VIEWER', 'OPERATOR', 'MANAGER', 'APPROVER', 'AUDITOR', 'ORG_ADMIN')
    )
);

CREATE INDEX IF NOT EXISTS idx_group_app_access_org_app
    ON auth.group_app_access (org_id, sub_app_id)
    WHERE is_active = true;

CREATE INDEX IF NOT EXISTS idx_group_app_access_group
    ON auth.group_app_access (group_id)
    WHERE is_active = true;

-- Access Group -> Org + Sub-App + Granular Resource/Asset permission
CREATE TABLE IF NOT EXISTS auth.group_asset_permissions (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    group_id         UUID NOT NULL REFERENCES auth.access_groups(id) ON DELETE CASCADE,
    org_id           UUID NOT NULL REFERENCES auth.organizations(id) ON DELETE CASCADE,
    sub_app_id       UUID NOT NULL REFERENCES auth.sub_apps(id) ON DELETE CASCADE,
    resource_type    VARCHAR(64) NOT NULL,
    resource_id      UUID NULL,
    access_level     VARCHAR(32) NOT NULL,
    constraints_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    is_active        BOOLEAN NOT NULL DEFAULT true,
    created_by       UUID NULL REFERENCES auth.users(id) ON DELETE SET NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    CONSTRAINT chk_group_asset_permissions_level CHECK (
        access_level IN ('NONE', 'READ', 'WRITE', 'MANAGE', 'APPROVE', 'ADMIN')
    )
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_group_asset_perm_specific
    ON auth.group_asset_permissions (group_id, org_id, sub_app_id, resource_type, resource_id)
    WHERE resource_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_group_asset_perm_wildcard
    ON auth.group_asset_permissions (group_id, org_id, sub_app_id, resource_type)
    WHERE resource_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_group_asset_perm_org_app_resource
    ON auth.group_asset_permissions (org_id, sub_app_id, resource_type, resource_id)
    WHERE is_active = true;

CREATE INDEX IF NOT EXISTS idx_group_asset_perm_group
    ON auth.group_asset_permissions (group_id)
    WHERE is_active = true;

-- ============================================================================
-- 6. Platform Admins (Kule Super Admin & Platform Auditor)
-- ============================================================================
CREATE TABLE IF NOT EXISTS auth.platform_admins (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    group_id    UUID NULL REFERENCES auth.access_groups(id) ON DELETE CASCADE,
    role        VARCHAR(32) NOT NULL,
    granted_by  UUID NULL REFERENCES auth.users(id) ON DELETE SET NULL,
    granted_at  TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    expires_at  TIMESTAMPTZ NULL,
    CONSTRAINT chk_platform_admins_role CHECK (role IN ('KULE_SUPER_ADMIN', 'PLATFORM_AUDITOR')),
    CONSTRAINT chk_platform_admins_subject_xor CHECK ((user_id IS NOT NULL) <> (group_id IS NOT NULL))
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_platform_admins_user_role
    ON auth.platform_admins (user_id, role)
    WHERE user_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_platform_admins_group_role
    ON auth.platform_admins (group_id, role)
    WHERE group_id IS NOT NULL;

-- ============================================================================
-- 7. Refresh Tokens (Server-Side Org-Scoped Sessions & Act-As Tracking)
-- ============================================================================
CREATE TABLE IF NOT EXISTS auth.refresh_tokens (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    token_hash      VARCHAR(128) UNIQUE NOT NULL,
    token_family_id UUID NOT NULL DEFAULT gen_random_uuid(),
    active_org_id   UUID NULL REFERENCES auth.organizations(id) ON DELETE SET NULL,
    act_as          BOOLEAN NOT NULL DEFAULT false,
    act_as_reason   TEXT NULL,
    act_as_expires_at TIMESTAMPTZ NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    revoked_at      TIMESTAMPTZ NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now())
);

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family
    ON auth.refresh_tokens (token_family_id);

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_user_active
    ON auth.refresh_tokens (user_id)
    WHERE revoked_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_expires_active
    ON auth.refresh_tokens (expires_at)
    WHERE revoked_at IS NULL;

-- ============================================================================
-- 8. Append-Only Access Audit Log (Immutable Evidence)
-- ============================================================================
CREATE TABLE IF NOT EXISTS auth.access_audit_log (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    occurred_at     TIMESTAMPTZ NOT NULL DEFAULT timezone('UTC', now()),
    actor_user_id   UUID NULL,
    actor_username  VARCHAR(150) NOT NULL,
    action          VARCHAR(64) NOT NULL,
    from_org_id     UUID NULL,
    to_org_id       UUID NULL,
    target_type     VARCHAR(64) NULL,
    target_id       UUID NULL,
    is_super_admin  BOOLEAN NOT NULL DEFAULT false,
    reason          TEXT NULL,
    ip_hash         VARCHAR(128) NULL,
    user_agent_hash VARCHAR(128) NULL,
    before_json     JSONB NULL,
    after_json      JSONB NULL
);

CREATE INDEX IF NOT EXISTS idx_access_audit_log_to_org_occurred
    ON auth.access_audit_log (to_org_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_access_audit_log_actor_occurred
    ON auth.access_audit_log (actor_user_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_access_audit_log_action_occurred
    ON auth.access_audit_log (action, occurred_at DESC);

CREATE OR REPLACE FUNCTION auth.enforce_access_audit_log_append_only()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'auth.access_audit_log is strictly append-only; % is forbidden', TG_OP;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_access_audit_log_immutable_row ON auth.access_audit_log;
CREATE TRIGGER trg_access_audit_log_immutable_row
    BEFORE UPDATE OR DELETE ON auth.access_audit_log
    FOR EACH ROW EXECUTE FUNCTION auth.enforce_access_audit_log_append_only();

DROP TRIGGER IF EXISTS trg_access_audit_log_immutable_truncate ON auth.access_audit_log;
CREATE TRIGGER trg_access_audit_log_immutable_truncate
    BEFORE TRUNCATE ON auth.access_audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION auth.enforce_access_audit_log_append_only();

-- ============================================================================
-- 9. Bootstrap Seed Access Groups & Initial Admin Assignments (CTE-bound)
-- ============================================================================
-- Global Kule Super Admins group
INSERT INTO auth.access_groups (org_id, slug, display_name, description, idp_provider, is_active)
SELECT NULL, 'kule-super-admins', 'Kule Super Admins', 'Global platform administrators across all organizations', 'LOCAL', true
WHERE NOT EXISTS (
    SELECT 1 FROM auth.access_groups WHERE org_id IS NULL AND LOWER(slug) = 'kule-super-admins'
);

-- Bind global Kule Super Admins group to KULE_SUPER_ADMIN platform role
INSERT INTO auth.platform_admins (group_id, role)
SELECT ag.id, 'KULE_SUPER_ADMIN'
FROM auth.access_groups ag
WHERE ag.org_id IS NULL AND LOWER(ag.slug) = 'kule-super-admins'
ON CONFLICT DO NOTHING;

-- Per-org Org Admins group for every seeded organization
INSERT INTO auth.access_groups (org_id, slug, display_name, description, idp_provider, is_active)
SELECT o.id, 'org-admins', o.name || ' Admins', 'Organization administrators for ' || o.name, 'LOCAL', true
FROM auth.organizations o
WHERE NOT EXISTS (
    SELECT 1 FROM auth.access_groups ag
    WHERE ag.org_id = o.id AND LOWER(ag.slug) = 'org-admins'
);

-- Grant each org's 'org-admins' group ORG_ADMIN tier on released Wave 1 apps (access + tracker)
INSERT INTO auth.group_app_access (group_id, org_id, sub_app_id, base_tier, is_active)
SELECT ag.id, ag.org_id, sa.id, 'ORG_ADMIN', true
FROM auth.access_groups ag
CROSS JOIN auth.sub_apps sa
WHERE ag.org_id IS NOT NULL
  AND LOWER(ag.slug) = 'org-admins'
  AND sa.code IN ('access', 'tracker')
ON CONFLICT (group_id, org_id, sub_app_id) DO NOTHING;

-- Bootstrap existing dev superadmin user (keolawong) if present
INSERT INTO auth.platform_admins (user_id, role)
SELECT u.id, 'KULE_SUPER_ADMIN'
FROM auth.users u
WHERE LOWER(u.username) = 'keolawong'
ON CONFLICT DO NOTHING;

INSERT INTO auth.user_access_groups (user_id, group_id)
SELECT u.id, ag.id
FROM auth.users u
JOIN auth.access_groups ag
  ON (ag.org_id IS NULL AND LOWER(ag.slug) = 'kule-super-admins')
  OR (ag.org_id IS NOT NULL AND LOWER(ag.slug) = 'org-admins')
WHERE LOWER(u.username) = 'keolawong'
ON CONFLICT (user_id, group_id) DO NOTHING;

-- Bootstrap sbabicz as Balloon Fiesta Org Admin if present
INSERT INTO auth.user_access_groups (user_id, group_id)
SELECT u.id, ag.id
FROM auth.users u
JOIN auth.organizations o ON LOWER(o.slug) = 'balloon-fiesta'
JOIN auth.access_groups ag ON ag.org_id = o.id AND LOWER(ag.slug) = 'org-admins'
WHERE LOWER(u.username) = 'sbabicz'
ON CONFLICT (user_id, group_id) DO NOTHING;

-- ============================================================================
-- 10. Explicit Runtime Role Grants (also reinforced by R__grant_role_permissions)
-- ============================================================================
GRANT USAGE ON SCHEMA auth TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA auth TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA auth TO ${db_app_user};
REVOKE UPDATE, DELETE, TRUNCATE ON auth.access_audit_log FROM ${db_app_user};
GRANT SELECT, INSERT ON auth.access_audit_log TO ${db_app_user};
