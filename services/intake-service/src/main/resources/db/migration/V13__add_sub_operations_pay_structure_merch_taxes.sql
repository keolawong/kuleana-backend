-- V13: Add sub-operations, pay structure, fees, merchandise, tax configs, and submission pricing columns

CREATE TABLE IF NOT EXISTS registration.registration_sub_operations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    form_version_id UUID NOT NULL REFERENCES registration.registration_form_versions(id) ON DELETE CASCADE,
    name VARCHAR(255) NOT NULL,
    description TEXT,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order INT NOT NULL DEFAULT 0,
    pay_structure_type VARCHAR(32) NOT NULL DEFAULT 'FREE'
        CHECK (pay_structure_type IN ('FREE', 'FLAT', 'PER_EVENT', 'TIERED')),
    flat_fee_cents INT NOT NULL DEFAULT 0,
    per_event_fee_cents INT NOT NULL DEFAULT 0,
    first_event_fee_cents INT NOT NULL DEFAULT 0,
    additional_event_fee_cents INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_registration_sub_operations_version
    ON registration.registration_sub_operations (form_version_id, sort_order);

ALTER TABLE registration.registration_jobs
    ADD COLUMN IF NOT EXISTS sub_operation_id UUID REFERENCES registration.registration_sub_operations(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_registration_jobs_sub_operation
    ON registration.registration_jobs (form_version_id, sub_operation_id);

ALTER TABLE registration.registration_options
    ADD COLUMN IF NOT EXISTS sub_operation_id UUID REFERENCES registration.registration_sub_operations(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_registration_options_sub_operation
    ON registration.registration_options (form_version_id, sub_operation_id);

CREATE TABLE IF NOT EXISTS registration.registration_fees (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    form_version_id UUID NOT NULL REFERENCES registration.registration_form_versions(id) ON DELETE CASCADE,
    sub_operation_id UUID REFERENCES registration.registration_sub_operations(id) ON DELETE CASCADE,
    name VARCHAR(255) NOT NULL,
    description TEXT,
    fee_type VARCHAR(16) NOT NULL CHECK (fee_type IN ('FLAT', 'PERCENTAGE')),
    amount_cents INT NOT NULL DEFAULT 0,
    percentage_bps INT NOT NULL DEFAULT 0,
    apply_scope VARCHAR(32) NOT NULL DEFAULT 'PER_ORDER'
        CHECK (apply_scope IN ('PER_ORDER', 'PER_SUB_OP', 'PER_EVENT')),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INT NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_registration_fees_version
    ON registration.registration_fees (form_version_id, sort_order);

CREATE TABLE IF NOT EXISTS registration.registration_merchandise (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    form_version_id UUID NOT NULL REFERENCES registration.registration_form_versions(id) ON DELETE CASCADE,
    sub_operation_id UUID REFERENCES registration.registration_sub_operations(id) ON DELETE SET NULL,
    name VARCHAR(255) NOT NULL,
    description TEXT,
    price_cents INT NOT NULL DEFAULT 0,
    image_url TEXT,
    variants_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    max_quantity_per_order INT,
    is_taxable BOOLEAN NOT NULL DEFAULT TRUE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INT NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_registration_merchandise_version
    ON registration.registration_merchandise (form_version_id, sort_order);

CREATE TABLE IF NOT EXISTS registration.registration_tax_configs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    form_version_id UUID NOT NULL UNIQUE REFERENCES registration.registration_form_versions(id) ON DELETE CASCADE,
    events_tax_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    events_tax_bps INT NOT NULL DEFAULT 0,
    events_tax_label VARCHAR(100),
    merch_tax_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    merch_tax_bps INT NOT NULL DEFAULT 0,
    merch_tax_label VARCHAR(100)
);

CREATE TABLE IF NOT EXISTS registration.registration_submission_merchandise (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    submission_id UUID NOT NULL REFERENCES registration.registration_submissions(id) ON DELETE CASCADE,
    merchandise_id UUID NOT NULL REFERENCES registration.registration_merchandise(id),
    sub_operation_id UUID,
    variant_label VARCHAR(100),
    quantity INT NOT NULL CHECK (quantity > 0),
    unit_price_cents INT NOT NULL,
    line_total_cents INT NOT NULL,
    is_taxable BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE INDEX IF NOT EXISTS idx_registration_submission_merchandise_sub
    ON registration.registration_submission_merchandise (submission_id);

ALTER TABLE registration.registration_submissions
    ADD COLUMN IF NOT EXISTS total_fee_cents INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS pricing_breakdown_json JSONB;

GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA registration TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA registration TO ${db_app_user};
