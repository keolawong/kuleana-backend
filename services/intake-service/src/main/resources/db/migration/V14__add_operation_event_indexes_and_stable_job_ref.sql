-- V14: Backfill stable external_job_ref on registration_jobs and add operation/event lookup indexes

UPDATE registration.registration_jobs
SET external_job_ref = id::text
WHERE external_job_ref IS NULL OR BTRIM(external_job_ref) = '';

CREATE INDEX IF NOT EXISTS idx_registration_forms_org_ext_event
    ON registration.registration_forms (org_id, external_event_id);

CREATE INDEX IF NOT EXISTS idx_registration_jobs_external_ref
    ON registration.registration_jobs (external_job_ref);

GRANT USAGE ON SCHEMA registration TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA registration TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA registration TO ${db_app_user};
