-- V3: Add org-scoped question categories for form builder field tagging and compliance detection

CREATE TABLE IF NOT EXISTS registration.question_categories (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id UUID NOT NULL,
    code VARCHAR(64) NOT NULL,
    label VARCHAR(255) NOT NULL,
    description TEXT,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_question_categories_org_code UNIQUE (org_id, code)
);

CREATE INDEX IF NOT EXISTS idx_question_categories_org_active_sort
    ON registration.question_categories (org_id, is_active, sort_order);

GRANT SELECT, INSERT, UPDATE, DELETE ON registration.question_categories TO ${db_app_user};
