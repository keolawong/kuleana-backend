-- V6: Add min_age and max_age columns to registration_jobs

ALTER TABLE registration.registration_jobs
    ADD COLUMN IF NOT EXISTS min_age INTEGER,
    ADD COLUMN IF NOT EXISTS max_age INTEGER;
