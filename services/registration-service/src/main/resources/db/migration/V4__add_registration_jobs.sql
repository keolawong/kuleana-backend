-- V4: Add registration_jobs table and link registration_options to jobs with sort_order

CREATE TABLE IF NOT EXISTS registration.registration_jobs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    form_version_id UUID NOT NULL REFERENCES registration.registration_form_versions(id) ON DELETE CASCADE,
    title VARCHAR(255) NOT NULL,
    description TEXT,
    location VARCHAR(255),
    requirements TEXT,
    sort_order INTEGER NOT NULL DEFAULT 0,
    external_job_ref VARCHAR(255)
);

CREATE INDEX IF NOT EXISTS idx_registration_jobs_form_version
    ON registration.registration_jobs (form_version_id, sort_order);

ALTER TABLE registration.registration_options
    ADD COLUMN IF NOT EXISTS job_id UUID REFERENCES registration.registration_jobs(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS sort_order INTEGER NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_registration_options_version_job
    ON registration.registration_options (form_version_id, job_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON registration.registration_jobs TO ${db_app_user};
