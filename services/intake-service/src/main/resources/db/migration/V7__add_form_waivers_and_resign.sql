-- V7: Add per-form customizable waivers, role-gating, enforcement policy, and re-sign control

ALTER TABLE registration.agreement_templates
    ADD COLUMN IF NOT EXISTS form_id UUID REFERENCES registration.registration_forms(id) ON DELETE CASCADE,
    ADD COLUMN IF NOT EXISTS visible_to_roles JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS enforcement_policy VARCHAR(32) NOT NULL DEFAULT 'STATUS_ONLY',
    ADD COLUMN IF NOT EXISTS requires_resign BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE registration.agreement_templates
    DROP CONSTRAINT IF EXISTS uq_agreement_templates_org_key_ver;

CREATE UNIQUE INDEX IF NOT EXISTS uq_agreement_templates_org_form_key_ver
    ON registration.agreement_templates (
        org_id,
        COALESCE(form_id, '00000000-0000-0000-0000-000000000000'::uuid),
        template_key,
        version
    );

CREATE INDEX IF NOT EXISTS idx_agreement_templates_org_form_active
    ON registration.agreement_templates (org_id, form_id, is_active);
