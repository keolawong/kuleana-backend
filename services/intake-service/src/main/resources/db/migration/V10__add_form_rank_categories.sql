-- V10: Add rank_categories_json to registration_forms (tournament level) and rank_selection_mode to registration_jobs (event level)

ALTER TABLE registration.registration_forms
    ADD COLUMN IF NOT EXISTS rank_categories_json JSONB NOT NULL DEFAULT '[]'::jsonb;

ALTER TABLE registration.registration_jobs
    ADD COLUMN IF NOT EXISTS rank_selection_mode VARCHAR(32) NOT NULL DEFAULT 'CATEGORIES';
