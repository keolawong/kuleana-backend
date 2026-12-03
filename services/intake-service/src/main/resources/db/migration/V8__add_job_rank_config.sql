-- V8: Add ranks_json and rank_classes_json to registration_jobs for tournament events

ALTER TABLE registration.registration_jobs
    ADD COLUMN IF NOT EXISTS ranks_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS rank_classes_json JSONB NOT NULL DEFAULT '[]'::jsonb;
