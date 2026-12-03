-- V9: Add rank_categories_json to registration_jobs so ranks are children of rank categories

ALTER TABLE registration.registration_jobs
    ADD COLUMN IF NOT EXISTS rank_categories_json JSONB NOT NULL DEFAULT '[]'::jsonb;
